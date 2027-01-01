import NextFfmpegVerified.BitReader

/-!
# AAC ADTS header safety proofs

ADTS (Audio Data Transport Stream) is the self-contained AAC frame format used
in MPEG-TS and some ADTS streams. This module parses the fixed 7-byte header
and proves that every field stays inside its specification range and that the
declared frame length covers the header.
-/

namespace NextFfmpegVerified
namespace AAC

structure AdtsHeader where
  mpegVersion : UInt8
  protectionAbsent : Bool
  profile : UInt8
  samplingFrequencyIndex : UInt8
  channelConfiguration : UInt8
  frameLength : Nat
  headerSize : Nat
  numRawDataBlocks : UInt8

/-- MPEG version: 0 = MPEG-4, 1 = MPEG-2. -/
def adtsVersion (b1 : UInt8) : UInt8 := (b1 >>> 3) &&& 1

/-- ADTS layer bits. They must be 0. -/
def adtsLayer (b1 : UInt8) : UInt8 := (b1 >>> 1) &&& 3

/-- 1 means there is no CRC after the fixed header. -/
def adtsProtectionAbsent (b1 : UInt8) : Bool := (b1 &&& 1) != 0

def adtsProfile (b2 : UInt8) : UInt8 := (b2 >>> 6) &&& 3

def adtsSamplingIndex (b2 : UInt8) : UInt8 := (b2 >>> 2) &&& 15

def adtsChannelConfig (b2 b3 : UInt8) : UInt8 :=
  ((b2 &&& 1) <<< 2) ||| ((b3 >>> 6) &&& 3)

def adtsFrameLength (b3 b4 b5 : UInt8) : Nat :=
  ((b3 &&& 3).toNat <<< 11) ||| (b4.toNat <<< 3) ||| ((b5 >>> 5).toNat)

def adtsNumRawBlocks (b6 : UInt8) : UInt8 := b6 &&& 3

def adtsHeaderSize (b1 : UInt8) : Nat :=
  if adtsProtectionAbsent b1 then 7 else 9

/-- Parses an ADTS frame header. Rejects a short buffer, a bad sync word,
a non-zero layer, a reserved sampling frequency, and a frame length that does
not cover the header or exceeds the supplied buffer. -/
def parseAdts (data : ByteArray) : Option AdtsHeader :=
  if data.size < 7 then none
  else if data.get! 0 != 0xFF then none
  else if (data.get! 1 &&& 0xF6) != 0xF0 then none
  else if adtsSamplingIndex (data.get! 2) > 12 then none
  else if adtsFrameLength (data.get! 3) (data.get! 4) (data.get! 5) <
      adtsHeaderSize (data.get! 1) then none
  else if adtsFrameLength (data.get! 3) (data.get! 4) (data.get! 5) > data.size then none
  else
    some
      { mpegVersion := adtsVersion (data.get! 1)
        protectionAbsent := adtsProtectionAbsent (data.get! 1)
        profile := adtsProfile (data.get! 2)
        samplingFrequencyIndex := adtsSamplingIndex (data.get! 2)
        channelConfiguration := adtsChannelConfig (data.get! 2) (data.get! 3)
        frameLength := adtsFrameLength (data.get! 3) (data.get! 4) (data.get! 5)
        headerSize := adtsHeaderSize (data.get! 1)
        numRawDataBlocks := adtsNumRawBlocks (data.get! 6) }

theorem samplingIndex_le (b : UInt8) : adtsSamplingIndex b ≤ 15 := by
  unfold adtsSamplingIndex
  revert b; decide

theorem profile_le (b : UInt8) : adtsProfile b ≤ 3 := by
  unfold adtsProfile
  revert b; decide

theorem channelConfig_lt (b2 b3 : UInt8) : adtsChannelConfig b2 b3 < 8 := by
  unfold adtsChannelConfig
  revert b2 b3; decide

theorem numRawBlocks_le (b : UInt8) : adtsNumRawBlocks b ≤ 3 := by
  unfold adtsNumRawBlocks
  revert b; decide

theorem version_le (b : UInt8) : adtsVersion b ≤ 1 := by
  unfold adtsVersion
  revert b; decide

theorem frameLength_le (b3 b4 b5 : UInt8) : adtsFrameLength b3 b4 b5 ≤ 8191 := by
  unfold adtsFrameLength
  have h3 : (b3 &&& 3).toNat ≤ 3 := by revert b3; decide
  have h4 : b4.toNat ≤ 255 := by have := b4.toNat_lt; omega
  have h5 : (b5 >>> 5).toNat ≤ 7 := by revert b5; decide
  have hor1 : ((b3 &&& 3).toNat <<< 11) ||| (b4.toNat <<< 3) ≤
      ((b3 &&& 3).toNat <<< 11) + (b4.toNat <<< 3) := Nat.or_le_add
  have hor2 : (((b3 &&& 3).toNat <<< 11) ||| (b4.toNat <<< 3)) ||| ((b5 >>> 5).toNat) ≤
      (((b3 &&& 3).toNat <<< 11) ||| (b4.toNat <<< 3)) + ((b5 >>> 5).toNat) := Nat.or_le_add
  rw [Nat.shiftLeft_eq, Nat.shiftLeft_eq] at hor1 hor2 ⊢
  omega

theorem headerSize_bounds (b1 : UInt8) : 7 ≤ adtsHeaderSize b1 ∧ adtsHeaderSize b1 ≤ 9 := by
  unfold adtsHeaderSize
  revert b1; decide

/-- A successful ADTS parse has valid field ranges, the frame length covers the
header, and the declared frame fits in the supplied buffer. -/
theorem parseAdts_spec {data : ByteArray} {hdr : AdtsHeader}
    (h : parseAdts data = some hdr) :
    hdr.samplingFrequencyIndex.toNat ≤ 12 ∧
      hdr.channelConfiguration.toNat < 8 ∧
      hdr.profile.toNat ≤ 3 ∧
      hdr.numRawDataBlocks.toNat ≤ 3 ∧
      hdr.headerSize ≤ hdr.frameLength ∧
      hdr.frameLength ≤ 8191 ∧
      hdr.frameLength ≤ data.size := by
  unfold parseAdts at h
  split at h
  · simp at h
  · split at h
    · simp at h
    · split at h
      · simp at h
      · split at h
        · simp at h
        · rename_i hsfi
          split at h
          · simp at h
          · rename_i hlen
            split at h
            · simp at h
            · rename_i hbuffer
              simp only [Option.some.injEq] at h
              subst h
              refine ⟨?_, ?_, ?_, ?_, ?_, ?_, ?_⟩
              · exact Nat.le_of_not_gt hsfi
              · exact channelConfig_lt (data.get! 2) (data.get! 3)
              · exact profile_le (data.get! 2)
              · exact numRawBlocks_le (data.get! 6)
              · exact Nat.le_of_not_gt hlen
              · exact frameLength_le (data.get! 3) (data.get! 4) (data.get! 5)
              · exact Nat.le_of_not_gt hbuffer

end AAC
end NextFfmpegVerified
