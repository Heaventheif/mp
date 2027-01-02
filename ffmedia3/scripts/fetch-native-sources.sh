#!/usr/bin/env bash
#
# Downloads and unpacks the third-party sources needed by scripts/build-native.sh
# into native/sources/ (which is git-ignored). Re-running is a no-op once a
# version is unpacked.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SOURCES="${FFMEDIA3_SOURCES_DIR:-$ROOT/native/sources}"
mkdir -p "$SOURCES"

FFMPEG_VERSION="9.0.3"
LIBASS_VERSION="0.17.5"
HARFBUZZ_VERSION="15.2.0"
FREETYPE_VERSION="VER-2-15-0"
FRIBIDI_VERSION="1.0.18"
LIBUNIBREAK_VERSION="libunibreak_8_0_1"
DAV1D_VERSION="1.6.0"

# fetch <target-dir> <directory-name-inside-archive> <url>
fetch() {
  local target="$1" inner="$2" url="$3"
  if [[ -d "$SOURCES/$target" ]]; then
    echo "Already have $target"
    return
  fi
  echo "Fetching $url"
  local archive="$SOURCES/download.$$.tar"
  curl -fsSL --retry 3 -o "$archive" "$url"
  case "$url" in
    *.tar.xz) tar -xJf "$archive" -C "$SOURCES" ;;
    *.tar.gz|*.tgz) tar -xzf "$archive" -C "$SOURCES" ;;
    *) echo "Unknown archive type: $url" >&2; exit 1 ;;
  esac
  rm -f "$archive"
  mv "$SOURCES/$inner" "$SOURCES/$target"
}

fetch ffmpeg      "ffmpeg-$FFMPEG_VERSION"      "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz"
fetch freetype    "freetype-$FREETYPE_VERSION"  "https://github.com/freetype/freetype/archive/refs/tags/$FREETYPE_VERSION.tar.gz"
fetch harfbuzz    "harfbuzz-$HARFBUZZ_VERSION"  "https://github.com/harfbuzz/harfbuzz/releases/download/$HARFBUZZ_VERSION/harfbuzz-$HARFBUZZ_VERSION.tar.xz"
fetch fribidi     "fribidi-$FRIBIDI_VERSION"    "https://github.com/fribidi/fribidi/releases/download/v$FRIBIDI_VERSION/fribidi-$FRIBIDI_VERSION.tar.xz"
fetch libass      "libass-$LIBASS_VERSION"      "https://github.com/libass/libass/releases/download/$LIBASS_VERSION/libass-$LIBASS_VERSION.tar.xz"
fetch libunibreak "libunibreak-$LIBUNIBREAK_VERSION" "https://github.com/adah1972/libunibreak/archive/refs/tags/$LIBUNIBREAK_VERSION.tar.gz"
# AV1 decoding through libdav1d (scripts/build-native.sh --with-dav1d); FFmpeg's own AV1 decoder
# stays the fallback in builds without it.
fetch dav1d       "dav1d-$DAV1D_VERSION"       "https://github.com/videolan/dav1d/archive/refs/tags/$DAV1D_VERSION.tar.gz"

ls -1 "$SOURCES"
