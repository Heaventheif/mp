package app.player.playback.client

import androidx.media3.common.Format

data class UnsupportedFormat(val trackType: Int, val names: List<String>)

/** MIME-only friendly name (shared by track formats and plain UI metadata). */
fun friendlyFormatName(mime: String, codecs: String? = null): String {
    val m = mime.lowercase()
    return when {
        m.startsWith("audio/vnd.dts.uhd") -> "DTS:X"
        m.startsWith("audio/vnd.dts.hd;profile=lbr") -> "DTS Express"
        m.startsWith("audio/vnd.dts.hd") -> "DTS-HD"
        m.startsWith("audio/vnd.dts") -> "DTS"
        m == "audio/eac3-joc" -> "Dolby Atmos (E-AC-3 JOC)"
        m == "audio/eac3" -> "Dolby Digital Plus (E-AC-3)"
        m == "audio/ac3" -> "Dolby Digital (AC-3)"
        m == "audio/ac4" -> "Dolby AC-4"
        m == "audio/true-hd" -> "Dolby TrueHD"
        m == "audio/mpeg-l2" -> "MP2"
        m == "audio/mpeg-l1" -> "MP1"
        m == "audio/mpeg" -> "MP3"
        m == "audio/mp4a-latm" -> "AAC"
        m == "audio/opus" -> "Opus"
        m == "audio/vorbis" -> "Vorbis"
        m == "audio/flac" -> "FLAC"
        m == "audio/alac" -> "ALAC"
        m == "audio/amr" || m == "audio/3gpp" -> "AMR-NB"
        m == "audio/amr-wb" -> "AMR-WB"
        m == "audio/raw" -> "PCM"
        m == "audio/x-wav" || m == "audio/wav" || m == "audio/vnd.wave" -> "WAV"
        m == "audio/x-flac" -> "FLAC"
        m == "audio/x-ms-wma" || m.startsWith("audio/x-wma") -> "WMA"
        m == "video/hevc" -> "HEVC (H.265)"
        m == "video/dolby-vision" -> "Dolby Vision"
        m == "video/avc" -> "H.264 (AVC)"
        m == "video/av01" -> "AV1"
        m == "video/x-vnd.on2.vp9" -> "VP9"
        m == "video/x-vnd.on2.vp8" -> "VP8"
        m == "video/mpeg2" -> "MPEG-2"
        m == "video/mp4v-es" -> "MPEG-4 Part 2"
        m == "video/divx" -> "DivX"
        m == "video/mp4" -> "MP4"
        m == "video/quicktime" -> "MOV"
        m == "video/x-msvideo" -> "AVI"
        m == "video/x-flv" -> "FLV"
        m == "video/x-matroska" -> "Matroska (MKV)"
        m == "video/webm" -> "WebM"
        m == "video/3gpp" -> "3GP"
        m == "video/mp2t" -> "MPEG-TS"
        m == "video/x-ms-wmv" || m == "video/wvc1" -> "WMV"
        m.isNotEmpty() -> {
            val raw = m.substringAfter('/').removePrefix("x-").removePrefix("vnd.")
                .substringBefore(';').uppercase()
            if (!codecs.isNullOrBlank()) "$raw ($codecs)" else raw
        }

        else -> codecs?.takeIf { it.isNotBlank() } ?: "?"
    }
}

fun friendlyFormatName(format: Format): String = friendlyFormatName(
    format.sampleMimeType ?: format.containerMimeType ?: "",
    format.codecs
)
