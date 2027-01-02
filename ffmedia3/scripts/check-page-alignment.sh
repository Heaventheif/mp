#!/usr/bin/env bash
# Checks that every shared object of a built ffmedia3 tree is loadable on devices with 16 KiB
# pages (Android 15+): the LOAD segments of an ELF file must be aligned to at least 16384 bytes.
#
#   scripts/check-page-alignment.sh [<ffmedia3 source tree>]
#
# Needs `readelf` (binutils on the desktop) or `llvm-readelf` (the NDK's toolchain/bin); it
# reads any ELF, so the desktop tool works on the Android libraries. Exits 1 when a library is
# misaligned, 2 when no shared object was found.
set -u
ROOT="${1:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
READER=""
for candidate in "${LLVM_READELF:-}" llvm-readelf readelf greadelf; do
  [ -n "$candidate" ] && command -v "$candidate" >/dev/null 2>&1 && { READER="$candidate"; break; }
done
[ -n "$READER" ] || { echo "FAIL no readelf or llvm-readelf found" >&2; exit 2; }
mapfile -t libraries < <(find "$ROOT"/ffmedia3-*/src/main/jniLibs -name '*.so' 2>/dev/null | sort)
[ "${#libraries[@]}" -gt 0 ] || { echo "FAIL no shared object under ffmedia3-*/src/main/jniLibs (build the native libraries first)" >&2; exit 2; }
status=0
for library in "${libraries[@]}"; do
  # One line per LOAD segment; its last field is the alignment (hexadecimal).
  misaligned=0
  while read -r segment; do
    align=$((segment))
    if [ "$align" -lt 16384 ]; then misaligned=1; fi
  done < <("$READER" -lW "$library" | awk '$1 == "LOAD" { print $NF }')
  if [ "$misaligned" -ne 0 ]; then
    status=1
    echo "FAIL ${library#"$ROOT"/}: a LOAD segment is aligned below 16 KiB"
  else
    echo "ok   ${library#"$ROOT"/}: 16 KiB aligned"
  fi
done
exit $status
