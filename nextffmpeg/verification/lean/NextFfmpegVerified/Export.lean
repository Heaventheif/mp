import NextFfmpegVerified.H264
import NextFfmpegVerified.AAC

/-!
# C ABI for the verified parsers

These functions are exported with `@[export]` so Lean's C backend produces
plain C entry points. The JNI bridge in `core/src/main/cpp/verified_jni.cpp`
calls them. They return packed 64-bit field records; zero means the input was
rejected.

Packed layouts (bit 0 is the least significant bit):

* `nextffmpeg_h264_nal_header`: bit 0 = ok, bits 1-5 = nal_unit_type,
  bits 6-7 = nal_ref_idc.
* `nextffmpeg_h264_sps_header`: bit 0 = ok, bits 1-8 = profile_idc,
  bits 9-16 = constraint flags, bits 17-24 = level_idc, bits 25-56 =
  seq_parameter_set_id, bits 57-63 = consumed bits.
* `nextffmpeg_aac_adts_header`: bit 0 = ok, bits 1-13 = frame length,
  bits 14-17 = sampling frequency index, bits 18-20 = channel configuration,
  bits 21-22 = profile, bit 23 = protection absent, bit 24 = MPEG version,
  bits 25-26 = raw data blocks, bits 27-33 = header size.
* `nextffmpeg_h264_unescape_rbsp`: removes emulation-prevention bytes and
  returns a new Lean `ByteArray`.
-/

namespace NextFfmpegVerified

@[export nextffmpeg_h264_nal_header]
def exportNalHeader (data : ByteArray) : UInt64 :=
  if data.size = 0 then 0
  else
    match H264.parseNalHeader? (data.get! 0) with
    | none => 0
    | some hdr =>
      (1 : UInt64) ||| (hdr.nalUnitType.toUInt64 <<< 1) ||| (hdr.nalRefIdc.toUInt64 <<< 6)

@[export nextffmpeg_h264_sps_header]
def exportSpsHeader (data : ByteArray) : UInt64 :=
  match H264.parseSps data with
  | none => 0
  | some hdr =>
      (1 : UInt64) ||| (hdr.profileIdc.toUInt64 <<< 1) |||
      (hdr.constraintFlags.toUInt64 <<< 9) |||
      (hdr.levelIdc.toUInt64 <<< 17) |||
      ((hdr.spsId.toUInt64 &&& 0xFFFFFFFF) <<< 25) |||
      ((hdr.bitsConsumed.toUInt64 &&& 0x7F) <<< 57)

@[export nextffmpeg_h264_unescape_rbsp]
def exportUnescapeRbsp (data : ByteArray) : ByteArray :=
  H264.unescapeRbsp data

@[export nextffmpeg_aac_adts_header]
def exportAdtsHeader (data : ByteArray) : UInt64 :=
  match AAC.parseAdts data with
  | none => 0
  | some hdr =>
      (1 : UInt64) ||| ((hdr.frameLength.toUInt64 &&& 0x1FFF) <<< 1) |||
      (hdr.samplingFrequencyIndex.toUInt64 <<< 14) |||
      (hdr.channelConfiguration.toUInt64 <<< 18) |||
      (hdr.profile.toUInt64 <<< 21) |||
      ((if hdr.protectionAbsent then (1 : UInt64) else 0) <<< 23) |||
      (hdr.mpegVersion.toUInt64 <<< 24) |||
      (hdr.numRawDataBlocks.toUInt64 <<< 25) |||
      ((hdr.headerSize.toUInt64 &&& 0x7F) <<< 27)

end NextFfmpegVerified
