# Changelog

All notable changes to **DialMesh** are documented in this file.

## [3.0.0] — `v3.0-premium`

### Added
- **AMOLED 3.0 Monochrome Design System**: Strict pure black and grayscale palette (`#000000`, `#080808`, `#101010`, `#171717`, `#252525`, `#FFFFFF`, `#BDBDBD`, `#858585`) with zero chromatic accents.
- **120 Hz & 60 Hz Motion System (`MotionSystem`)**: Spring-driven transitions, in-app *Reduce Animations* toggle and `AnimationIntensity` (`OFF` / `SUBTLE` / `NORMAL`) combined with Android `ANIMATOR_DURATION_SCALE`.
- **Adaptive 6-Section Navigation**: `Accueil`, `Appareils`, `Appels`, `Relais`, `Diagnostics`, `Paramètres` + dedicated `Technologies Bluetooth` sub-page, `NavigationBar` / `NavigationRail`, tab state preservation (`rememberSaveableStateHolder`), and coherent `BackHandler`.
- **Advanced Device Management (`PeerLocalProfileStore`)**: Filter chips (`Tous`, `Favoris`, `Connectés`, `Détectés`), local peer renaming (`RenamePeerAliasDialog`), favorites, persisted connection history (bounded atomic JSON), and configurable `autoReconnectEnabled`.
- **Diagnostic Self-Test Suite (`DiagnosticSelfTestRunner`)**: 7 real executable tests (Bluetooth availability, discovery, transport, connection, local Opus audio, E2EE cryptography, Mesh routing) with honest `NOT_TESTED` reporting when no peer is connected, plus sanitized report export.
- **Real Telemetry Visuals**: `MeasuredTrafficPulseIndicator` and `ActiveMicIndicator` strictly driven by real measured traffic and active microphone RMS.

### Changed
- Bumped `versionCode` to `4` and `versionName` to `3.0.0`.
- Expanded automated unit/integration test suite to **72 / 72 passing tests**.

---

## [2.1.0] — `v2.1-amoled`

### Added
- Pure AMOLED monochrome visual identity (`#000000`) and fluid Compose animations driven by real Bluetooth and audio states.
- Monochrome adaptive launcher icon.

---

## [2.0.0] — `v2.0-modernized`

### Added
- Multi-technology Bluetooth architecture (`BluetoothTransportManager`): Classic RFCOMM voice + BLE Advertising (8-byte non-sensitive payload) + BLE GATT Client/Server signaling + automatic Dual Mode detection + hardware capability inspector (`AndroidBluetoothHardwareInspector`).
- Dedicated *Technologies Bluetooth* screen displaying real hardware status (Classic, RFCOMM, BLE, GATT, Advertising, A2DP, HFP, LE Audio LC3, and honest *Unsupported* status for Bluetooth Mesh SIG).
- Silent-by-default audio policy (`SoundNotificationPolicy`), removing 56K modem audio synthesis.
- Modern Material 3 / One UI interface replacing the retro 1990s terminal aesthetic.

---

## [1.0.0] — `v1.0-baseline`

### Added
- Initial 11-module native Android architecture (Kotlin, Jetpack Compose, C++/JNI).
- Bluetooth Classic RFCOMM voice transport (physically validated between Samsung Galaxy S25 Android 17 and Xiaomi Redmi 13C Android 15).
- Native Xiph Opus 1.5.2 compiled with 16 KB (`0x4000`) ELF alignment.
- End-to-end encryption (`Ed25519`, `X25519`, `ChaCha20-Poly1305`, 128-packet anti-replay, `SafetyNumber`).
- Loop-free application-layer Mesh routing and opt-in E2EE-opaque relay engine.
