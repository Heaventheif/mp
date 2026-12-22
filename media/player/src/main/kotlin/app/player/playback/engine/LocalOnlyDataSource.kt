package app.player.playback.engine

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import android.content.Context
import java.io.IOException

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LocalOnlyDataSource(private val upstream: DataSource) : DataSource {

    class NetworkMediaBlockedException(uri: android.net.Uri) :
        IOException("network media sources are not allowed: $uri")

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme?.lowercase()

        if (isRemote(scheme)) {
            throw NetworkMediaBlockedException(dataSpec.uri)
        }
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): android.net.Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }

    companion object {
        internal fun isRemote(scheme: String?): Boolean =
            app.player.domain.usecase.ResolveExternalPlayUseCase.isRemoteScheme(scheme)

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun factory(context: Context): DataSource.Factory = DataSource.Factory {
            LocalOnlyDataSource(
                DefaultDataSource.Factory(context).createDataSource()
            )
        }
    }
}
