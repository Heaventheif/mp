#!/usr/bin/env python3
"""Run the external fs_media test package against a source tree or source ZIP.

The source tree is never modified. Tests and test-only Gradle configuration are
overlaid on a temporary copy, checked against the build-file hashes in
manifest.json, and removed with the temporary directory after the run.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
MANIFEST = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))

DB_DEPS = """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.room.testing)
}
"""

TEST_CONFIGS = {
    "app": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "core/model": """dependencies {
    testImplementation(libs.junit)
}
""",
    "core/database": DB_DEPS + """
android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    sourceSets {
        getByName("test") {
            assets.srcDirs(files("$projectDir/schemas"))
        }
    }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "1536m"
}
""",
    "data/library": DB_DEPS,
    "data/online": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "data/prefs": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "feature/library": """dependencies {
    testImplementation(libs.junit)
}
""",
    "feature/player-audio": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "feature/player-video": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "media/audio-dsp": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "media/player-client": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
""",
    "media/player": """dependencies {
    testImplementation(libs.media3.decoder.av1)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "1536m"
}
""",
    "feature/settings": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
""",
    "media/subtitle": """dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.xmlpull.api)
    testImplementation(libs.kxml2)
}
""",
}

MODULE_TASKS = {
    "app": ":app:testDebugUnitTest",
    "core/model": ":core:model:test",
    "core/database": ":core:database:testDebugUnitTest",
    "data/library": ":data:library:testDebugUnitTest",
    "data/online": ":data:online:testDebugUnitTest",
    "data/prefs": ":data:prefs:testDebugUnitTest",
    "feature/library": ":feature:library:testDebugUnitTest",
    "feature/player-audio": ":feature:player-audio:testDebugUnitTest",
    "feature/player-video": ":feature:player-video:testDebugUnitTest",
    "media/audio-dsp": ":media:audio-dsp:testDebugUnitTest",
    "media/player-client": ":media:player-client:testDebugUnitTest",
    "media/player": ":media:player:testDebugUnitTest",
    "feature/settings": ":feature:settings:testDebugUnitTest",
    "media/subtitle": ":media:subtitle:testDebugUnitTest",
}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fail(message: str, code: int = 2) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(code)


def locate_source(source: Path, work: Path) -> Path:
    if source.is_dir():
        target = work / "project"
        shutil.copytree(
            source,
            target,
            ignore=shutil.ignore_patterns(
                ".git", ".gradle", ".kotlin", ".cxx", ".idea", "build",
                "local.properties", "*.iml", "*.apk", "*.aab", "*.log"
            ),
        )
        return target
    if source.is_file() and source.suffix.lower() == ".zip":
        extracted = work / "extracted"
        with zipfile.ZipFile(source) as archive:
            root = extracted.resolve()
            for info in archive.infolist():
                target = (extracted / info.filename).resolve()
                try:
                    target.relative_to(root)
                except ValueError:
                    fail(f"unsafe path in source ZIP: {info.filename}")
            archive.extractall(extracted)
        matches = list(extracted.rglob("settings.gradle.kts"))
        if len(matches) != 1:
            fail(f"expected one settings.gradle.kts in ZIP, found {len(matches)}")
        return matches[0].parent
    fail(f"source must be a project folder or ZIP: {source}")
    return work


def verify_binding(project: Path) -> None:
    app_build = project / "app" / "build.gradle.kts"
    if not app_build.is_file():
        fail("app/build.gradle.kts is missing from the source")
    text = app_build.read_text(encoding="utf-8")
    match = re.search(r'versionName\s*=\s*"([^"]+)"', text)
    if match is None:
        # This project computes versionName from val baseVersionName = "x.y.z".
        match = re.search(r'val\s+baseVersionName\s*=\s*"([^"]+)"', text)
    actual_version = match.group(1) if match else None
    expected_version = MANIFEST["sourceVersion"]
    if actual_version != expected_version:
        fail(f"source version mismatch: package needs {expected_version}, source is {actual_version}")

    mismatches = []
    for rel, expected in MANIFEST["buildFileHashes"].items():
        path = project / rel
        if not path.is_file():
            mismatches.append(f"{rel}: missing")
        elif sha256(path) != expected:
            mismatches.append(f"{rel}: hash changed")
    if mismatches:
        fail(
            "build-file hash mismatch; update the test package before running:\n  "
            + "\n  ".join(mismatches)
        )
    print(
        f"Binding OK: source {actual_version}, test package {MANIFEST['packageVersion']}, "
        f"{len(MANIFEST['buildFileHashes'])} build files matched."
    )


def overlay_tests(project: Path) -> list[str]:
    tests_root = ROOT / "tests"
    modules = []
    for rel in MANIFEST["modules"]:
        module_dir = tests_root / rel
        target = project / rel
        if not (target / "build.gradle.kts").is_file():
            fail(f"module {rel} is absent from the source tree")
        if rel not in TEST_CONFIGS or rel not in MODULE_TASKS:
            fail(f"module {rel} has no runner configuration")
        shutil.copytree(module_dir, target, dirs_exist_ok=True)
        build_file = target / "build.gradle.kts"
        build_file.write_text(
            build_file.read_text(encoding="utf-8") + "\n" + TEST_CONFIGS[rel]
            + "\ntasks.withType<Test>().configureEach {\n    maxHeapSize = \"768m\"\n}\n",
            encoding="utf-8",
        )
        modules.append(rel)
    return modules


def summarize(project: Path, modules: list[str]) -> None:
    tests = failures = errors = skipped = 0
    for module in modules:
        results = project / module / "build" / "test-results"
        if not results.is_dir():
            continue
        for xml_file in results.rglob("TEST-*.xml"):
            try:
                suite = ET.parse(xml_file).getroot()
            except ET.ParseError:
                continue
            tests += int(suite.attrib.get("tests", 0))
            failures += int(suite.attrib.get("failures", 0))
            errors += int(suite.attrib.get("errors", 0))
            skipped += int(suite.attrib.get("skipped", 0))
    print(
        f"Test summary: {tests} tests, {failures + errors} failed, {skipped} skipped."
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=Path, help="source project folder or source ZIP")
    parser.add_argument(
        "--module", action="append", dest="modules",
        choices=sorted(MODULE_TASKS), help="limit the run to one module (repeatable)"
    )
    parser.add_argument("--keep-temp", action="store_true", help="keep the temporary copy for inspection")
    parser.add_argument("--gradle-arg", action="append", default=[], help="extra argument passed to Gradle")
    args = parser.parse_args()

    work = Path(tempfile.mkdtemp(prefix="fs_media_tests_"))
    try:
        project = locate_source(args.source.resolve(), work)
        verify_binding(project)
        available = overlay_tests(project)
        selected = args.modules or available
        unknown = [m for m in selected if m not in available]
        if unknown:
            fail(f"selected modules are not in this test package: {', '.join(unknown)}")
        tasks = [MODULE_TASKS[m] for m in selected]
        print("Tests overlaid on temporary copy. Modules:", ", ".join(selected))
        print("Gradle tasks:", " ".join(tasks))

        env = os.environ.copy()
        toolchain = Path.home() / "toolchain"
        if not env.get("JAVA_HOME") and (toolchain / "jdk").is_dir():
            env["JAVA_HOME"] = str(toolchain / "jdk")
        if not env.get("ANDROID_HOME") and (toolchain / "android-sdk").is_dir():
            env["ANDROID_HOME"] = str(toolchain / "android-sdk")
        cmd = ["bash", "./gradlew", "--no-daemon", "--console=plain", *tasks, *args.gradle_arg]
        print("Running:", " ".join(cmd))
        rc = subprocess.run(cmd, cwd=project, env=env).returncode
        summarize(project, selected)
        return rc
    finally:
        if args.keep_temp:
            print("Temporary copy kept at", work)
        else:
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
