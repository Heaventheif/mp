# fs_media 1.8.4 test package

This package holds the JVM unit tests for the fs_media source tree. The source
tree contains no `src/test` folders and no test dependencies.

## Layout

- `tests/<module>/src/test/...` — test sources for each module.
- `tests/nextffmpeg/core/src/test/...` and `.../src/androidTest/...` — the unit and
  instrumented tests of the vendored nextffmpeg core, kept here from the library's own folders.
- `manifest.json` — source version, package version, and SHA-256 hashes of the
  build files the tests were written for.
- `run-tests.py` — checks the version and hashes, copies the source to a temporary
  folder, overlays the tests and test-only Gradle configuration there, and runs
  the requested test tasks.

The source tree is never changed by the runner.

## Run

Requirements: Python 3.10+, a JDK compatible with the project, and an Android SDK
with the compile SDK installed. Set `JAVA_HOME` and `ANDROID_HOME` if they are not
already in the environment.

```sh
python3 run-tests.py --source /path/to/fs_media
python3 run-tests.py --source /path/to/fs_media-1.8.4.zip
python3 run-tests.py --source /path/to/fs_media --module core/model --module data/library
```

The runner exits with code 2 and a clear message when the source version or any
build-file hash differs from `manifest.json`. In that case, update the test
package before using its results. The runner stops on a Gradle failure and
returns Gradle's exit code.

The runner script itself is not part of the package as shipped in this source tree
(see documents/ISSUES.md TEST-1); until it is restored the JVM tests are BLOCKED.

## Covered modules

`app`, `core/model`, `core/database`, `data/library`, `data/online`, `data/prefs`,
`feature/library`, `feature/player-audio`, `feature/player-video`, `feature/settings`,
`media/audio-dsp`, `media/player-client`, `media/player`, and `media/subtitle`, plus the
vendored `nextffmpeg/core` (the library's own unit tests; its instrumented tests need a device).
