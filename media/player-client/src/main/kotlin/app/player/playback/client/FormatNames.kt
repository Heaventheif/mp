package app.player.playback.client

import androidx.media3.common.Format

data class UnsupportedFormat(val trackType: Int, val names: List<String>)

fun friendlyFormatName(format: Format): String {
    val mime = (format.sampleMimeType ?: format.containerMimeType ?: "").lowercase()
    return when {
        mime.startsWith("audio/vnd.dts.uhd") -> "DTS:X"
        mime.startsWith("audio/vnd.dts.hd;profile=lbr") -> "DTS Express"
        mime.startsWith("audio/vnd.dts.hd") -> "DTS-HD"
        mime.startsWith("audio/vnd.dts") -> "DTS"
        mime == "audio/eac3-joc" -> "Dolby Atmos (E-AC-3 JOC)"
        mime == "audio/eac3" -> "Dolby Digital Plus (E-AC-3)"
        mime == "audio/ac3" -> "Dolby Digital (AC-3)"
        mime == "audio/ac4" -> "Dolby AC-4"
        mime == "audio/true-hd" -> "Dolby TrueHD"
        mime == "audio/mpeg-l2" -> "MP2"
        mime == "audio/mpeg-l1" -> "MP1"
        mime == "audio/mpeg" -> "MP3"
        mime == "audio/mp4a-latm" -> "AAC"
        mime == "audio/opus" -> "Opus"
        mime == "audio/vorbis" -> "Vorbis"
        mime == "audio/flac" -> "FLAC"
        mime == "audio/alac" -> "ALAC"
        mime == "audio/amr" || mime == "audio/3gpp" -> "AMR-NB"
        mime == "audio/amr-wb" -> "AMR-WB"
        mime == "audio/raw" -> "PCM"
        mime == "audio/x-ms-wma" || mime.startsWith("audio/x-wma") -> "WMA"
        mime == "video/hevc" -> "HEVC (H.265)"
        mime == "video/dolby-vision" -> "Dolby Vision"
        mime == "video/avc" -> "H.264 (AVC)"
        mime == "video/av01" -> "AV1"
        mime == "video/x-vnd.on2.vp9" -> "VP9"
        mime == "video/x-vnd.on2.vp8" -> "VP8"
        mime == "video/mpeg2" -> "MPEG-2"
        mime == "video/mp4v-es" -> "MPEG-4 Part 2"
        mime == "video/divx" -> "DivX"
        mime == "video/x-ms-wmv" || mime == "video/wvc1" -> "WMV"
        mime.isNotEmpty() -> {
            val raw = mime.substringAfter('/').removePrefix("x-").removePrefix("vnd.")
                .substringBefore(';').uppercase()
            val codecs = format.codecs
            if (!codecs.isNullOrBlank()) "$raw ($codecs)" else raw
        }

        else -> format.codecs?.takeIf { it.isNotBlank() } ?: "?"
    }
}
