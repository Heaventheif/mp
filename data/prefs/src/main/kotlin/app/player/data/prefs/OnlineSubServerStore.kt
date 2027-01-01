package app.player.data.prefs

import kotlinx.coroutines.flow.flowOn
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.player.core.log.AppLogger
import app.player.core.model.ServerEndpoint
import app.player.core.model.SubServerSave
import app.player.core.suspendCatching
import app.player.domain.OnlineSubServerRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class OnlineSubServerStore(
    private val context: Context,
    private val log: AppLogger
) : OnlineSubServerRepository {

    private object K {
        val subServerUrl = stringPreferencesKey("sub_server_url")
        val subServerToken = stringPreferencesKey("sub_server_token")
        val sendHash = booleanPreferencesKey("send_sub_hash")
    }

    private val ds get() = context.settingsDataStore

    private val tokenCrypto = TokenCrypto(log)

    // M16: the legacy-token migration is idempotent; run it once per process
    // instead of on every subServerNow() read.
    @Volatile
    private var legacyTokenMigrated = false

    override val subServerUrl: Flow<String> =
        ds.data.map { it[K.subServerUrl] ?: "" }.distinctUntilChanged()

    override val hasSubServerToken: Flow<Boolean> =
        // An undecryptable (e.g. invalidated Keystore key) token counts as not saved.
        // Keystore decryption is IPC + AES-GCM: deduplicate raw values first and keep it off Main.
        ds.data.map { it[K.subServerToken] ?: "" }
            .distinctUntilChanged()
            .map { tokenCrypto.decrypt(it).isNotBlank() }
            .distinctUntilChanged()
            .flowOn(kotlinx.coroutines.Dispatchers.IO)

    override suspend fun subServerNow(): Pair<String, String> {
        if (!legacyTokenMigrated && migrateLegacyToken()) {
            legacyTokenMigrated = true
        }
        val p = ds.data.first()
        return (p[K.subServerUrl] ?: "") to tokenCrypto.decrypt(p[K.subServerToken] ?: "")
    }

    /** Returns true when the token is encrypted (or nothing needed migration). */
    suspend fun migrateLegacyToken(): Boolean {
        if (!tokenNeedsEncryption(
                suspendCatching { ds.data.first()[K.subServerToken] }.getOrNull(),
                tokenCrypto::isEncrypted
            )
        ) return true
        var ok = true
        suspendCatching {
            ds.edit {

                val current = it[K.subServerToken] ?: return@edit
                if (current.isBlank() || tokenCrypto.isEncrypted(current)) return@edit
                val enc = tokenCrypto.encryptOrNull(current)
                if (enc == null) {
                    ok = false
                    return@edit
                }
                it[K.subServerToken] = enc
            }
        }.onFailure { ok = false }
        return ok
    }

    override suspend fun setSubServer(url: String, token: String?): SubServerSave {
        val u = url.trim().trimEnd('/')
        if (u.isNotEmpty() && !ServerEndpoint.looksAcceptable(u)) return SubServerSave.InvalidUrl
        if (u.isEmpty()) {
            // Clearing the URL clears the token too; never encrypt/validate a token for it.
            clearSubServer()
            return SubServerSave.Saved
        }
        val t = token?.trim()?.takeIf { it.isNotEmpty() }
        val encrypted = if (t == null) null else tokenCrypto.encryptOrNull(t)
            ?: return SubServerSave.TokenNotSaved
        if (t == null) {
            val saved = suspendCatching { ds.data.first() }.getOrNull()
                ?: return SubServerSave.TokenRequired
            // Decryptability, not mere presence: an invalidated Keystore key means no usable token.
            val hasToken = tokenCrypto.decrypt(saved[K.subServerToken] ?: "").isNotBlank()
            val oldUrl = saved[K.subServerUrl] ?: ""
            if (subServerTokenRequired(hasToken, oldUrl, u)) return SubServerSave.TokenRequired
        }
        ds.edit {
            // A token that fails to decrypt today may decrypt later: never let it
            // follow the URL to a different endpoint.
            val dropToken = encrypted == null &&
                endpointChanged(it[K.subServerUrl] ?: "", u)
            it[K.subServerUrl] = u
            if (encrypted != null) it[K.subServerToken] = encrypted
            else if (dropToken) it[K.subServerToken] = ""
        }
        return SubServerSave.Saved
    }

    override suspend fun clearSubServer() {
        ds.edit {
            it[K.subServerUrl] = ""
            it[K.subServerToken] = ""
        }
    }

    override val sendSubFingerprint: Flow<Boolean> =
        ds.data.map { it[K.sendHash] ?: true }.distinctUntilChanged()

    override suspend fun setSendSubFingerprint(enabled: Boolean) {
        ds.edit { it[K.sendHash] = enabled }
    }

    companion object {

        internal fun tokenNeedsEncryption(
            stored: String?,
            isEncrypted: (String) -> Boolean
        ): Boolean = stored != null && stored.isNotBlank() && !isEncrypted(stored)

        internal fun subServerTokenRequired(
            hasSavedToken: Boolean,
            oldUrl: String,
            newUrl: String
        ): Boolean {
            if (!hasSavedToken) return false
            return endpointChanged(oldUrl, newUrl)
        }

        internal fun endpointChanged(oldUrl: String, newUrl: String): Boolean =
            ServerEndpoint.endpointKeyOf(oldUrl) != ServerEndpoint.endpointKeyOf(newUrl)
    }
}
