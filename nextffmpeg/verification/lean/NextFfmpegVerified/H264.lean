import NextFfmpegVerified.BitReader

/-!
# H.264 bitstream safety proofs

This module contains a small, self-contained H.264 header parser:

* NAL unit header (`forbidden_zero_bit`, `nal_ref_idc`, `nal_unit_type`);
* RBSP unescaping (removing `0x03` emulation-prevention bytes);
* the fixed SPS header (`profile_idc`, constraint flags, `level_idc`,
  `seq_parameter_set_id`);
* the AVCDecoderConfigurationRecord header used in MP4/MKV extradata.

The theorems prove that a successful parse never reads outside the input and
that every parsed field stays inside its specification range.
-/

namespace NextFfmpegVerified
namespace H264

open BitReader

/-- The first byte of an H.264 NAL unit (ISO/IEC 14496-10, 7.3.1). -/
structure NalHeader where
  forbiddenZeroBit : Bool
  nalRefIdc : UInt8
  nalUnitType : UInt8

def parseNalHeader (byte : UInt8) : NalHeader :=
  { forbiddenZeroBit := (byte >>> 7) != 0
    nalRefIdc := (byte >>> 5) &&& 3
    nalUnitType := byte &&& 31 }

/-- Parses a NAL header and rejects the reserved `forbidden_zero_bit == 1`. -/
def parseNalHeader? (byte : UInt8) : Option NalHeader :=
  if (parseNalHeader byte).forbiddenZeroBit then none else some (parseNalHeader byte)

theorem nalUnitType_lt (byte : UInt8) : (parseNalHeader byte).nalUnitType < 32 := by
  unfold parseNalHeader
  revert byte; decide

theorem nalRefIdc_lt (byte : UInt8) : (parseNalHeader byte).nalRefIdc < 4 := by
  unfold parseNalHeader
  revert byte; decide

theorem parseNalHeader?_forbidden {byte : UInt8} {hdr : NalHeader}
    (h : parseNalHeader? byte = some hdr) :
    hdr.forbiddenZeroBit = false ∧ hdr = parseNalHeader byte := by
  unfold parseNalHeader? at h
  split at h
  · simp at h
  · rename_i hf
    simp only [Option.some.injEq] at h
    subst h
    exact ⟨by simp [hf], rfl⟩

/-- Unescapes an RBSP: removes `0x03` after two zero bytes. `fuel` bounds the
number of input bytes that are inspected. -/
def unescapeFuel (data : ByteArray) : Nat → Nat → Nat → ByteArray → ByteArray
  | 0, _, _, out => out
  | fuel + 1, i, zeros, out =>
    if h : i < data.size then
      if zeros ≥ 2 ∧ data[i] = 3 then
        unescapeFuel data fuel (i + 1) 0 out
      else
        unescapeFuel data fuel (i + 1) (if data[i] = 0 then zeros + 1 else 0) (out.push data[i])
    else out

/-- Removes all emulation-prevention bytes from a NAL unit payload. -/
def unescapeRbsp (data : ByteArray) : ByteArray :=
  unescapeFuel data data.size 0 0 (ByteArray.emptyWithCapacity data.size)

theorem unescapeFuel_size (data : ByteArray) :
    ∀ (fuel i zeros : Nat) (out : ByteArray), i + fuel ≤ data.size →
      (unescapeFuel data fuel i zeros out).size ≤ out.size + fuel := by
  intro fuel
  induction fuel with
  | zero =>
    intro i zeros out _
    simp [unescapeFuel]
  | succ fuel ih =>
    intro i zeros out hinv
    rw [unescapeFuel]
    split
    · rename_i hlt
      split
      · exact Nat.le_trans (ih (i + 1) 0 out (by omega)) (by omega)
      · have hpush : (out.push (data[i])).size = out.size + 1 := ByteArray.size_push ..
        have hrec := ih (i + 1) (if data[i] = 0 then zeros + 1 else 0) (out.push data[i]) (by omega)
        omega
    · simp

/-- The unescaped RBSP is never longer than the NAL unit payload. -/
theorem unescapeRbsp_size_le (data : ByteArray) :
    (unescapeRbsp data).size ≤ data.size := by
  unfold unescapeRbsp
  have h := unescapeFuel_size data data.size 0 0
    (ByteArray.emptyWithCapacity data.size) (by omega)
  have hsize : (ByteArray.emptyWithCapacity data.size).size = 0 := rfl
  omega

/-- SPS fields needed to identify the stream configuration. -/
structure SpsHeader where
  profileIdc : UInt8
  constraintFlags : UInt8
  levelIdc : UInt8
  spsId : Nat
  bitsConsumed : Nat

/-- Parses the beginning of an H.264 sequence parameter set (RBSP, without the
NAL header). The full SPS syntax is much larger; these fields come first and
are enough to describe the stream. -/
def parseSps (data : ByteArray) : Option SpsHeader :=
  match ({ data := data, bitPos := 0 } : BitReader).readBits 8 with
  | none => none
  | some p1 =>
    match p1.2.readBits 8 with
    | none => none
    | some p2 =>
      match p2.2.readBits 8 with
      | none => none
      | some p3 =>
        match p3.2.readUE with
        | none => none
        | some p4 =>
          some
            { profileIdc := p1.1.toUInt8
              constraintFlags := p2.1.toUInt8
              levelIdc := p3.1.toUInt8
              spsId := p4.1
              bitsConsumed := p4.2.bitPos }

/-- A successful SPS parse consumes between 25 bits and the whole buffer, and
`seq_parameter_set_id` fits in 32 bits. -/
theorem parseSps_spec {data : ByteArray} {hdr : SpsHeader}
    (h : parseSps data = some hdr) :
    25 ≤ hdr.bitsConsumed ∧ hdr.bitsConsumed ≤ data.size * 8 ∧
      hdr.spsId < 2 ^ 32 - 1 := by
  unfold parseSps at h
  have hv0 : ({ data := data, bitPos := 0 } : BitReader).valid := by
    show (0 : Nat) ≤ data.size * 8
    omega
  split at h
  · simp at h
  · rename_i p1 h1
    split at h
    · simp at h
    · rename_i p2 h2
      split at h
      · simp at h
      · rename_i p3 h3
        split at h
        · simp at h
        · rename_i p4 h4
          simp only [Option.some.injEq] at h
          subst h
          have hs1 := BitReader.readBits_spec hv0 h1
          have hv1 : p1.2.valid := by
            have h := hs1.2.2.1
            have hd : p1.2.data = data := by simpa using hs1.1
            simp only [BitReader.valid, BitReader.totalBits] at h ⊢
            rw [hd]
            exact h
          have hs2 := BitReader.readBits_spec hv1 h2
          have hv2 : p2.2.valid := by
            have h := hs2.2.2.1
            have hd : p2.2.data = p1.2.data := hs2.1
            simp only [BitReader.valid, BitReader.totalBits] at h ⊢
            rw [hd]
            exact h
          have hs3 := BitReader.readBits_spec hv2 h3
          have hu := BitReader.readUE_spec h4
          have hpos1 : p1.2.bitPos = 8 := by
            simpa using hs1.2.1
          have hpos2 : p2.2.bitPos = 16 := by
            have h := hs2.2.1
            rw [hpos1] at h
            simpa using h
          have hpos3 : p3.2.bitPos = 24 := by
            have h := hs3.2.1
            rw [hpos2] at h
            simpa using h
          have hle4 : p4.2.bitPos ≤ data.size * 8 := by
            have h := hu.2.2.1
            have hdata : p3.2.data = data := by
              rw [hs3.1, hs2.1, hs1.1]
            have htot : p3.2.totalBits = data.size * 8 := by
              unfold BitReader.totalBits
              rw [hdata]
            rwa [htot] at h
          have hgt4 : 24 < p4.2.bitPos := by
            have h := hu.2.1
            rw [hpos3] at h
            exact h
          change 25 ≤ p4.2.bitPos ∧ p4.2.bitPos ≤ data.size * 8 ∧ p4.1 < 2 ^ 32 - 1
          exact ⟨by omega, hle4, hu.2.2.2⟩

/-- The fixed fields of an `AVCDecoderConfigurationRecord` (ISO/IEC 14496-15,
5.3.3.1). -/
structure AvcConfigRecord where
  configurationVersion : UInt8
  profileIndication : UInt8
  profileCompatibility : UInt8
  levelIndication : UInt8
  nalLengthSize : UInt8
  numOfSequenceParameterSets : UInt8

/-- Parses the first six bytes of an AVCDecoderConfigurationRecord. Rejects a
record that is too short, an unknown version, or reserved bits that are set. -/
def parseAvcConfigRecord (data : ByteArray) : Option AvcConfigRecord :=
  if data.size < 6 then none
  else if data.get! 0 != 1 then none
  else if (data.get! 4 &&& 0xFC) != 0 then none
  else if (data.get! 5 &&& 0xE0) != 0 then none
  else
    some
      { configurationVersion := data.get! 0
        profileIndication := data.get! 1
        profileCompatibility := data.get! 2
        levelIndication := data.get! 3
        nalLengthSize := (data.get! 4 &&& 3) + 1
        numOfSequenceParameterSets := data.get! 5 &&& 31 }

theorem nalLengthSize_bounds (x : UInt8) :
    1 ≤ ((x &&& 3) + 1).toNat ∧ ((x &&& 3) + 1).toNat ≤ 4 := by
  constructor <;> (revert x; decide)

theorem spsCount_bounds (x : UInt8) : (x &&& 31).toNat < 32 := by
  revert x; decide

/-- A successful record parse has a valid NAL length size (1, 2 or 4 bytes,
as far as this header can tell, 3 is also representable) and a bounded SPS
count. -/
theorem parseAvcConfigRecord_spec {data : ByteArray} {cfg : AvcConfigRecord}
    (h : parseAvcConfigRecord data = some cfg) :
    1 ≤ cfg.nalLengthSize.toNat ∧ cfg.nalLengthSize.toNat ≤ 4 ∧
      cfg.numOfSequenceParameterSets.toNat < 32 ∧
      cfg.configurationVersion = 1 := by
  unfold parseAvcConfigRecord at h
  split at h
  · simp at h
  · split at h
    · simp at h
    · rename_i hver
      split at h
      · simp at h
      · rename_i hlength
        split at h
        · simp at h
        · rename_i hsps
          simp only [Option.some.injEq] at h
          subst h
          refine ⟨?_, ?_, ?_, ?_⟩
          · exact (nalLengthSize_bounds (data.get! 4)).1
          · exact (nalLengthSize_bounds (data.get! 4)).2
          · exact spsCount_bounds (data.get! 5)
          · simpa using hver

end H264
end NextFfmpegVerified
