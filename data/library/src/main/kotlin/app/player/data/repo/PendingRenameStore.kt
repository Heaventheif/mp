package app.player.data.repo

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

class PendingRenameStore(

    private val file: File?
) {
    data class Record(
        val oldKey: String,
        val newKey: String?,
        val finalName: String
    )

    private val lock = Any()

    fun write(oldKey: String, newKey: String?, finalName: String) {
        val f = file ?: return
        synchronized(lock) {
            val tmp = File(f.parentFile, f.name + ".tmp")
            val props = Properties().apply {
                setProperty(KEY_OLD, oldKey)
                newKey?.let { setProperty(KEY_NEW, it) }
                setProperty(KEY_NAME, finalName)
            }
            FileOutputStream(tmp).use { out ->
                props.store(out, null)
                out.fd.sync()
            }
            if (!tmp.renameTo(f)) {
                val bytes = tmp.readBytes()
                check(bytes.isNotEmpty()) { "temp rename journal is empty" }
                FileOutputStream(f).use { out ->
                    out.write(bytes)
                    out.fd.sync()
                }
                tmp.delete()
            }
        }
    }

    fun read(): Record? {
        val f = file ?: return null
        synchronized(lock) {
            if (!f.isFile) return null
            val props = Properties()
            try {
                f.inputStream().use { props.load(it) }
            } catch (e: Exception) {
                return null
            }
            val oldKey = props.getProperty(KEY_OLD) ?: return null
            val finalName = props.getProperty(KEY_NAME) ?: return null
            return Record(oldKey, props.getProperty(KEY_NEW), finalName)
        }
    }

    fun clear() {
        val f = file ?: return
        synchronized(lock) {
            try {
                f.delete()
            } catch (_: Exception) {
            }
            try {
                File(f.parentFile, f.name + ".tmp").delete()
            } catch (_: Exception) {
            }
        }
    }

    private companion object {
        const val KEY_OLD = "oldKey"
        const val KEY_NEW = "newKey"
        const val KEY_NAME = "finalName"
    }
}
