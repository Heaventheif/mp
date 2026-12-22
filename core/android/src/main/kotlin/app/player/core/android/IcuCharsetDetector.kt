package app.player.core.android

import java.lang.reflect.Method

class IcuCharsetDetector : app.player.core.model.CharsetDetector {

    private class Api(
        val ctor: java.lang.reflect.Constructor<*>,
        val setText: Method,
        val detect: Method,
        val matchName: Method,
        val matchConfidence: Method
    )

    private val api: Api? by lazy {
        try {
            val detector = Class.forName("android.icu.text.CharsetDetector")
            val match = Class.forName("android.icu.text.CharsetMatch")
            Api(
                ctor = detector.getConstructor(),
                setText = detector.getMethod("setText", ByteArray::class.java),
                detect = detector.getMethod("detect"),
                matchName = match.getMethod("getName"),
                matchConfidence = match.getMethod("getConfidence")
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun detect(bytes: ByteArray): String? {
        val a = api ?: return null
        return try {
            val detector = a.ctor.newInstance()
            a.setText.invoke(detector, bytes)
            val match = a.detect.invoke(detector) ?: return null
            val confidence = a.matchConfidence.invoke(match) as Int
            if (confidence < 40) null else a.matchName.invoke(match) as? String
        } catch (_: Throwable) {
            null
        }
    }
}
