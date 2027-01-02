// Media3 MIME types (androidx.media3.common.MimeTypes) as literals, so that the native layer
// does not depend on the Java side. Shared by every native library: the demuxer names tracks
// with them, the audio and video decoders look their decoders up by them.
#pragma once

namespace ffmedia3 {

inline constexpr const char* kAudioAac = "audio/mp4a-latm";
inline constexpr const char* kAudioMpeg = "audio/mpeg";
inline constexpr const char* kAudioAc3 = "audio/ac3";
inline constexpr const char* kAudioEac3 = "audio/eac3";
inline constexpr const char* kAudioAc4 = "audio/ac4";
inline constexpr const char* kAudioDts = "audio/vnd.dts";
inline constexpr const char* kAudioDtsHd = "audio/vnd.dts.hd";
inline constexpr const char* kAudioTrueHd = "audio/true-hd";
inline constexpr const char* kAudioFlac = "audio/flac";
inline constexpr const char* kAudioOpus = "audio/opus";
inline constexpr const char* kAudioVorbis = "audio/vorbis";
inline constexpr const char* kAudioAlac = "audio/alac";
inline constexpr const char* kAudioAmrNb = "audio/3gpp";
inline constexpr const char* kAudioAmrWb = "audio/amr-wb";
inline constexpr const char* kAudioRaw = "audio/raw";
inline constexpr const char* kAudioGsm = "audio/gsm";
// The Microsoft variant of GSM 06.10 that WAV carries (AV_CODEC_ID_GSM_MS); its packets differ
// from plain GSM enough that FFmpeg has a decoder of its own for them, so the two flavours are
// told apart by MIME type the same way the codec ids are.
inline constexpr const char* kAudioGsmMs = "audio/gsm-ms";

inline constexpr const char* kVideoAvc = "video/avc";
inline constexpr const char* kVideoHevc = "video/hevc";
inline constexpr const char* kVideoVvc = "video/vvc";
inline constexpr const char* kVideoVp8 = "video/x-vnd.on2.vp8";
inline constexpr const char* kVideoVp9 = "video/x-vnd.on2.vp9";
inline constexpr const char* kVideoAv1 = "video/av01";
inline constexpr const char* kVideoMpeg = "video/mpeg";
inline constexpr const char* kVideoMpeg2 = "video/mpeg2";
inline constexpr const char* kVideoMp4v = "video/mp4v-es";
inline constexpr const char* kVideoMp42 = "video/mp42";
inline constexpr const char* kVideoDivx = "video/divx";
inline constexpr const char* kVideoH263 = "video/3gpp";
inline constexpr const char* kVideoFlv = "video/x-flv";
inline constexpr const char* kVideoVc1 = "video/wvc1";
inline constexpr const char* kVideoMjpeg = "video/mjpeg";

inline constexpr const char* kTextSsa = "text/x-ssa";
inline constexpr const char* kAppSubrip = "application/x-subrip";
inline constexpr const char* kTextVtt = "text/vtt";
inline constexpr const char* kAppPgs = "application/pgs";
inline constexpr const char* kAppVobsub = "application/vobsub";
inline constexpr const char* kAppDvbsubs = "application/dvbsubs";
// DivX bitmap subtitles (XSUB), which Media3 has no MIME type for; ffmedia3 decodes them with
// FFmpeg (io.ffmedia3.extractor.FfmpegSubtitleParserFactory).
inline constexpr const char* kTextXsub = "text/x-xsub";

inline constexpr const char* kImageJpeg = "image/jpeg";
inline constexpr const char* kImagePng = "image/png";
inline constexpr const char* kImageGif = "image/gif";
inline constexpr const char* kImageBmp = "image/bmp";
inline constexpr const char* kImageWebp = "image/webp";

inline constexpr const char* kFfmpegAudioPrefix = "audio/x-ffmpeg-";
inline constexpr const char* kFfmpegVideoPrefix = "video/x-ffmpeg-";

// Media3 C.ENCODING_PCM_* values, which are those of android.media.AudioFormat. (They are not
// a consecutive sequence: 1 is ENCODING_DEFAULT, 6 is ENCODING_E_AC3.)

}  // namespace ffmedia3
