#!/usr/bin/env python3
"""Cross-checks Kotlin `external fun` declarations with the JNI definitions.

A mismatched parameter or return type is only reported at runtime, when the
JVM resolves the native method (UnsatisfiedLinkError / NoSuchMethodError), so
it cannot be caught by compiling either side. This script parses both sides
and compares name, parameter types and return type.

Each Kotlin file holds one `object` whose name gives the JNI prefix
(`Java_dev_nextplayer_ffmpeg_<Object>_<method>`). Both FfmpegNative and
FfmpegAssNative are checked.

Usage: python3 -I jni_signature_check.py <Native.kt> [<Native.kt> ...] <cpp dir> [<cpp dir> ...]
"""
import re
import sys
from pathlib import Path

PACKAGE_PREFIX = "Java_dev_nextplayer_ffmpeg_"

# Kotlin type -> JNI type for parameters and return values.
KOTLIN_TO_JNI = {
    "Int": "jint",
    "Long": "jlong",
    "Boolean": "jboolean",
    "Float": "jfloat",
    "Double": "jdouble",
    "Short": "jshort",
    "ByteArray": "jbyteArray",
    "IntArray": "jintArray",
    "LongArray": "jlongArray",
    "FloatArray": "jfloatArray",
    "DoubleArray": "jdoubleArray",
    "ShortArray": "jshortArray",
    "BooleanArray": "jbooleanArray",
    "String": "jstring",
    "ByteBuffer": "jobject",
    "Bitmap": "jobject",
    "Surface": "jobject",
    "VideoDecoderOutputBuffer": "jobject",
    "Any": "jobject",
    "Array<ByteArray>": "jobjectArray",
    "Array<String>": "jobjectArray",
}


def split_top_level(text, separator=","):
    parts = []
    depth = 0
    current = []
    for char in text:
        if char in "<([":
            depth += 1
        elif char in ">)]":
            depth -= 1
        if char == separator and depth == 0:
            parts.append("".join(current))
            current = []
        else:
            current.append(char)
    parts.append("".join(current))
    return [part.strip() for part in parts if part.strip()]


def kotlin_object_name(source):
    match = re.search(r"\bobject\s+(\w+)", source)
    if match is None:
        raise SystemExit("No `object <Name>` declaration found in Kotlin source")
    return match.group(1)


def kotlin_signatures(source):
    """Returns {name: (return jni type, [param jni types])}."""
    # Remove comments so commented-out declarations are not counted.
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    source = re.sub(r"//[^\n]*", "", source)
    results = {}
    pattern = re.compile(
        r"\bexternal\s+fun\s+(?:<[^>]*>\s*)?(\w+)\s*\((.*?)\)\s*(?::\s*([\w.<>?]+))?\s*(?:=\s*[^{]+)?\{?\s*$",
        flags=re.S | re.M,
    )
    for match in pattern.finditer(source):
        name, params, return_type = match.group(1), match.group(2), match.group(3)
        param_types = []
        for param in split_top_level(params):
            # `name: Type` (possibly `vararg name: Type`); default values are
            # not possible on external functions.
            type_text = param.split(":", 1)[1].strip()
            if type_text.startswith("vararg "):
                type_text = type_text[len("vararg "):]
            if type_text.endswith("?"):
                type_text = type_text[:-1]
            if type_text not in KOTLIN_TO_JNI:
                raise SystemExit(f"{name}: unmapped Kotlin parameter type {type_text!r}")
            param_types.append(KOTLIN_TO_JNI[type_text])
        if return_type is None:
            return_jni = "void"
        else:
            base = return_type[:-1] if return_type.endswith("?") else return_type
            if base not in KOTLIN_TO_JNI:
                raise SystemExit(f"{name}: unmapped Kotlin return type {return_type!r}")
            return_jni = KOTLIN_TO_JNI[base]
        if name in results:
            raise SystemExit(f"duplicate Kotlin declaration {name}")
        results[name] = (return_jni, param_types)
    return results


def native_signatures(sources, objects):
    """Returns {(object, name): (return jni type, [param jni types], location)}."""
    results = {}
    definition = re.compile(
        r"JNIEXPORT\s+(\w+)\s+JNICALL\s*" + PACKAGE_PREFIX + r"(\w+)_(\w+)\s*\(([^)]*)\)",
    )
    for path, text in sources:
        text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        text = re.sub(r"//[^\n]*", "", text)
        for match in definition.finditer(text):
            return_type, obj, name, params = match.group(1), match.group(2), match.group(3), match.group(4)
            if obj not in objects:
                continue
            param_types = []
            for param in split_top_level(params):
                tokens = param.replace("*", "* ").split()
                if len(tokens) >= 2 and tokens[-1] != "*":
                    tokens = tokens[:-1]
                jni_type = "".join(tokens).replace("JNIEnv*", "JNIEnv")
                if jni_type in ("JNIEnv", "jclass") and not param_types:
                    jni_type = "JNIEnv"
                param_types.append(jni_type)
            key = (obj, name)
            if key in results:
                raise SystemExit(f"duplicate native definition {obj}.{name} in {path}")
            results[key] = (return_type, param_types, f"{path}:{text.count(chr(10), 0, match.start()) + 1}")
    return results


def main():
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    kotlin_files = [Path(arg) for arg in sys.argv[1:] if arg.endswith(".kt")]
    cpp_dirs = [Path(arg) for arg in sys.argv[1:] if not arg.endswith(".kt")]
    if not kotlin_files or not cpp_dirs:
        raise SystemExit(__doc__)

    kotlin = {}
    objects = set()
    for kotlin_path in kotlin_files:
        source = kotlin_path.read_text(encoding="utf-8")
        obj = kotlin_object_name(source)
        if obj in objects:
            raise SystemExit(f"duplicate Kotlin object {obj}")
        objects.add(obj)
        for name, signature in kotlin_signatures(source).items():
            kotlin[(obj, name)] = signature

    sources = []
    for directory in cpp_dirs:
        for path in sorted(directory.glob("*.cpp")):
            sources.append((path.name, path.read_text(encoding="utf-8")))
    native = native_signatures(sources, objects)

    failures = 0
    for (obj, name), (return_type, params) in kotlin.items():
        key = (obj, name)
        if key not in native:
            print(f"FAIL {obj}.{name}: declared in Kotlin but not defined natively")
            failures += 1
            continue
        native_return, native_params, location = native[key]
        # Every entry is an instance method of the Kotlin object: the native
        # side receives (JNIEnv*, jobject, ...).
        expected = ["JNIEnv", "jobject"] + params
        if native_params != expected:
            print(f"FAIL {obj}.{name} ({location}): parameters {native_params} != {expected}")
            failures += 1
        elif native_return != return_type:
            print(f"FAIL {obj}.{name} ({location}): return {native_return} != {return_type}")
            failures += 1
        else:
            print(f"ok   {obj}.{name}")
    for key in native:
        if key not in kotlin:
            print(f"FAIL {key[0]}.{key[1]}: defined natively ({native[key][2]}) but not declared in Kotlin")
            failures += 1

    print(f"\n{len(kotlin)} Kotlin declarations, {len(native)} native definitions, {failures} failures")
    if not kotlin or not native:
        print("FAIL: nothing was parsed on one side")
        failures += 1
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
