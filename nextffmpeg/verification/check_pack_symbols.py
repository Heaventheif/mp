#!/usr/bin/env python3
"""Checks that each built pack contains only the native libraries and JNI
entry points for its profile.

Run after native/build.sh and the pack JNI build have produced native
libraries:

    python3 verification/check_pack_symbols.py native/ffmpeg/output
    python3 verification/check_pack_symbols.py native/ffmpeg/output hevc

Pass profile names after the output directory to check only those profiles.

For every profile directory the script checks the shared libraries, verifies
which JNI entry points the JNI library exports with `nm`, and rejects libass
and ASS entry points in profiles that were built without ASS.
"""
import os
import shutil
import subprocess
import sys
from pathlib import Path

MAIN_LIBS = [
    "libavcodec.so",
    "libavformat.so",
    "libavutil.so",
    "libswresample.so",
    "libswscale.so",
    "libnextffmpeg.so",
]
ASS_PROFILE = "ass"
PROFILES = {
    # profile: (requires libass, requires FFmpeg, JNI library name)
    "lite": (False, True, "libnextffmpeg.so"),
    "hevc": (False, True, "libnextffmpeg.so"),
    "av1": (False, True, "libnextffmpeg.so"),
    "full": (True, True, "libnextffmpeg.so"),
    "ass": (True, False, "libnextffmpeg_ass.so"),
}
MAIN_JNI_PREFIX = "Java_dev_nextplayer_ffmpeg_FfmpegNative_"
ASS_JNI_PREFIX = "Java_dev_nextplayer_ffmpeg_FfmpegAssNative_"
REQUIRED_MAIN_SYMBOLS = [
    MAIN_JNI_PREFIX + "nativeGetVersion",
    MAIN_JNI_PREFIX + "nativeListDecoders",
    MAIN_JNI_PREFIX + "nativeHasDecoder",
]
REQUIRED_ASS_SYMBOLS = [
    ASS_JNI_PREFIX + "nativeHasAss",
    ASS_JNI_PREFIX + "nativeAssCreate",
]


def find_nm():
    for candidate in ("llvm-nm", "nm"):
        path = shutil.which(candidate)
        if path:
            return path
    raise SystemExit("No nm tool found (need llvm-nm or nm)")


def defined_symbols(nm, library):
    output = subprocess.run([nm, "-D", "--defined-only", str(library)], capture_output=True, text=True, check=True).stdout
    return {line.split()[-1] for line in output.splitlines() if line.split()}


def check_profile(nm, output, profile):
    requires_ass, requires_ffmpeg, jni_library = PROFILES[profile]
    root = output / profile
    failures = []
    if not root.is_dir():
        return [f"{profile}: missing output directory {root}"]
    abis = sorted(p.name for p in root.iterdir() if p.is_dir())
    if not abis:
        return [f"{profile}: no ABI directories in {root}"]

    for abi in abis:
        directory = root / abi
        expected = list(MAIN_LIBS) if requires_ffmpeg else []
        if jni_library != "libnextffmpeg.so":
            expected.append(jni_library)
        if not requires_ffmpeg:
            expected = [lib for lib in expected if lib not in MAIN_LIBS]
        if requires_ass:
            expected.append("libass.so")
        for library in expected:
            if not (directory / library).is_file():
                failures.append(f"{profile}/{abi}: missing {library}")
        if not requires_ass and (directory / "libass.so").exists():
            failures.append(f"{profile}/{abi}: libass.so must not be shipped in profile '{profile}'")
        if not requires_ffmpeg:
            for library in MAIN_LIBS[:-1]:
                if (directory / library).exists():
                    failures.append(f"{profile}/{abi}: {library} must not be shipped in profile '{profile}'")

        jni = directory / jni_library
        if not jni.is_file():
            continue
        symbols = defined_symbols(nm, jni)
        for symbol in REQUIRED_MAIN_SYMBOLS if jni_library == "libnextffmpeg.so" else []:
            if symbol not in symbols:
                failures.append(f"{profile}/{abi}: {jni_library} lacks {symbol}")
        if jni_library == "libnextffmpeg_ass.so":
            for symbol in REQUIRED_ASS_SYMBOLS:
                if symbol not in symbols:
                    failures.append(f"{profile}/{abi}: {jni_library} lacks {symbol}")
            for symbol in symbols:
                if symbol.startswith(MAIN_JNI_PREFIX):
                    failures.append(f"{profile}/{abi}: {jni_library} must not export {symbol}")
        if requires_ass:
            for symbol in REQUIRED_ASS_SYMBOLS:
                if jni_library == "libnextffmpeg.so" and symbol not in symbols:
                    failures.append(f"{profile}/{abi}: {jni_library} lacks {symbol}")
        else:
            for symbol in symbols:
                if symbol.startswith(ASS_JNI_PREFIX):
                    failures.append(f"{profile}/{abi}: {jni_library} exports {symbol} but profile has no libass")
    return failures


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    output = Path(sys.argv[1])
    profiles = sys.argv[2:] or list(PROFILES)
    unknown = [profile for profile in profiles if profile not in PROFILES]
    if unknown:
        raise SystemExit(f"Unknown profile(s): {', '.join(unknown)}; known: {', '.join(PROFILES)}")
    nm = find_nm()
    failures = []
    for profile in profiles:
        failures.extend(check_profile(nm, output, profile))
    if failures:
        for failure in failures:
            print("FAIL " + failure)
        sys.exit(1)
    print(f"ok: {len(profiles)} profile(s) ship the expected libraries and symbols: {', '.join(profiles)}")

if __name__ == "__main__":
    main()
