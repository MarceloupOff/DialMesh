# Contributing to DialMesh

Thank you for your interest in contributing to **DialMesh**!

## Core Principles

1. **Offline-First & Zero Telemetry**: Never add `INTERNET`, location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`), analytics, or cloud SDK dependencies.
2. **Real Behavior Only**: Never introduce fake Bluetooth devices, simulated connection states, or mocked diagnostic successes in production UI.
3. **Preserve Stability & Security**: Changes to `:protocol`, `:security`, `:bluetooth`, `:relay`, or `:call` must include unit/integration tests and preserve backward compatibility unless explicitly versioned.
4. **AMOLED Monochrome Consistency**: All UI additions in `:app` must use `AmoledPalette` tokens (strict monochrome grayscale, zero colored accents) and respect `LocalReduceMotion` / `LocalAnimationIntensity`.
5. **Silent by Default**: Do not add artificial modem sounds or unsolicited audio alerts.

## Development Environment

- **JDK**: 21
- **Android SDK**: `compileSdk = 36`, `minSdk = 31`
- **NDK**: `28.2.13676358`
- **CMake**: `3.22.1`
- Configure your local Android SDK path in `local.properties` (never committed) and your JDK via `JAVA_HOME` or `~/.gradle/gradle.properties` (never hardcode personal paths in `gradle.properties`).

## Running Build & Tests

```bash
# Linux / macOS
./gradlew assembleDebug testDebugUnitTest --console=plain
```

```powershell
# Windows PowerShell
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain
```

All unit tests across all 11 modules must pass with zero regressions before opening a pull request.

## Pull Request Checklist

- [ ] Code compiles cleanly with `./gradlew assembleDebug`
- [ ] Full test suite passes (`./gradlew testDebugUnitTest`)
- [ ] No new permissions added without updating `docs/PERMISSIONS.md`
- [ ] No `INTERNET` or location permissions added
- [ ] No secrets, keystores, APKs, or personal paths committed
- [ ] Physical device testing is reported honestly (mark as *Not tested on hardware* if untested)

## Code of Conduct

Please read and follow [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) in all interactions.
