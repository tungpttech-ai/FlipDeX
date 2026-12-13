# Internal Verification Guide (0.3.0)

This document defines local verification steps for the 0.3.0 internal management, sandbox, and signed-manifest integration.

> **Internal test only:** Do **not** perform public release signing, store/channel publishing, or bundle production endpoints during CI or internal verification.

## Prerequisites

- **JDK 21** (`JAVA_HOME` pointing to JDK 21)
- **Android SDK 35** (`ANDROID_HOME` / `ANDROID_SDK_ROOT` containing `platforms/android-35`)
- **Python 3.11+** with the standard `venv` module

## 1. Verify Wrapper & Dependency Integrity

Before running builds or tests, confirm that the Gradle wrapper and Python requirements remain pinned to trusted sources:

- `gradle/wrapper/gradle-wrapper.jar` matches the expected SHA-256 checksum in `.github/workflows/verify.yml`.
- `gradle/wrapper/gradle-wrapper.properties` uses an official `https://services.gradle.org/distributions/...` URL with `validateDistributionUrl=true`.
- `server/requirements.txt` pins `cryptography==49.0.0` and `waitress==3.0.2` with no custom index URLs or direct VCS/HTTP links.

## 2. Android Build & Unit Test Verification

Always pass `-PFLIPDEX_REPORT_URL=` so local verification and CI builds override `gradle.properties` and do **not** package the live report endpoint into `BuildConfig.REPORT_URL`.

```bash
./gradlew :app:testDebugUnitTest -PFLIPDEX_REPORT_URL= --no-daemon
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease -PFLIPDEX_REPORT_URL= --no-daemon
```

Confirm all expected unsigned/debug artifacts are produced:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

For optional on-device internal instrumentation testing (internal test devices only):

```bash
./gradlew :app:connectedDebugAndroidTest -PFLIPDEX_REPORT_URL= --no-daemon
```

## 3. Server Unit Test Verification (Isolated Venv)

Create an isolated Python virtual environment, install pinned server dependencies, and run `unittest discover` from the venv interpreter:

```bash
python3 -m venv .venv
.venv/bin/python -m pip install --no-cache-dir -r server/requirements.txt
.venv/bin/python -m unittest discover -s server -t server -v
```

## 4. Local Hygiene & Restrictions

- **No public signing or publishing:** Release artifacts built here remain unsigned (`app-release-unsigned.apk`). Never commit keystores, manifest signing private keys, or publish artifacts from internal test workflows.
- **Keep local state untracked:** Local secrets (`.env*`, `*.secret*`, `secrets/`), signing keys (`*.pem`, `*.key`, `*.jks`, `*.keystore`, `*.p12`, `*.pk8`), backups (`*.bak`, `*.backup`, `backups/`), SQLite databases and WAL/journal sidecars (`*.sqlite3-wal`, `*.sqlite3-shm`, `*.sqlite3-journal`, `*.db-wal`, `*.db-shm`), Kotlin caches (`.kotlin/`), and Python environments (`.venv/`, `venv/`) are ignored by `.gitignore` while test files remain tracked.
- **CI parity:** `.github/workflows/verify.yml` enforces these same Android (JDK 21, SDK 35, `-PFLIPDEX_REPORT_URL=`, unit tests, debug/androidTest/unsigned-release APKs) and isolated Python venv server checks on pull requests and pushes.
