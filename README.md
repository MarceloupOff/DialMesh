# DialMesh

**Private communication. Without the Internet.**

DialMesh is a native Android voice communication app (Kotlin, Jetpack Compose AMOLED Monochrome, native C++/JNI Opus 1.5.2) designed for **100% offline, peer-to-peer encrypted voice calls over Bluetooth** — with **no Internet, no Wi-Fi, no cellular network, no SIM card, and no central server**.

> **Free for everyone:** DialMesh is built to remain free for users — no mandatory subscription, no forced ads, and no paywall on core communication features.

---

## Résumé en français

**DialMesh** est une application Android native de communication vocale **100 % hors ligne**, fonctionnant exclusivement par **Bluetooth** (sans Internet, sans Wi-Fi, sans réseau mobile, sans carte SIM et sans serveur central).

- **Voix en temps réel** : transportée sur **Bluetooth Classic (BR/EDR RFCOMM)** avec encodage **Opus 1.5.2 natif** (aligné 16 Ko pour Android 15–17).
- **Découverte & signalisation** : **BLE Advertising & GATT** utilisés uniquement pour la découverte basse consommation et l'échange de métadonnées publiques (jamais pour la voix). DialMesh n'est **pas** compatible Bluetooth Mesh (SIG).
- **Chiffrement de bout en bout (E2EE)** : `Ed25519`, `X25519`, `HKDF-SHA256`, `ChaCha20-Poly1305`, anti-rejeu 128 paquets et vérification d'empreinte (`SafetyNumber` 60 chiffres).
- **Relais applicatifs volontaires** : désactivés par défaut (`opt-in` explicite), opaques au chiffrement E2EE, avec bouton d'arrêt immédiat.
- **Zéro permission `INTERNET`, zéro permission GPS/localisation**, interface **AMOLED Monochrome pur (`#000000`)** fluide 120 Hz / 60 Hz et silencieuse par défaut.

---

## How DialMesh Works

### 1. Bluetooth Transport Architecture
DialMesh separates transport roles cleanly to maximize reliability across Android hardware:

- **Voice Transport — Bluetooth Classic BR/EDR (`RFCOMM`)**: All real-time voice calls and multi-hop application relay frames travel over Bluetooth Classic RFCOMM sockets using a custom binary framing protocol with CRC32 validation and DoS protection.
- **Discovery & Signaling Only — Bluetooth Low Energy (`BLE`)**:
  - **BLE Advertising & Scanning** broadcast a compact, non-sensitive 8-byte payload (format version, capability mask, 4-byte public NodeId prefix, active/max RFCOMM slots — zero private keys, zero audio).
  - **BLE GATT Client & Server** exchange public identity summaries, capabilities, and bounded non-voice signaling (`<= 512 bytes`).
  - Devices detected as `BLE Only` are **never** advertised as voice-ready and cannot receive voice calls.
- **Not Bluetooth Mesh (SIG)**: DialMesh does **not** implement the Bluetooth SIG Mesh profile (which is designed for low-bandwidth IoT messaging, not real-time voice). Instead, DialMesh implements its own loop-free, application-layer relay routing over RFCOMM.

### 2. End-to-End Encryption (E2EE)
Every voice call is encrypted end-to-end between endpoints — intermediate relays only forward opaque encrypted packets and can never decrypt audio:

- **Identity**: `Ed25519` long-term keys protected via `AndroidKeyStore` (`AES-256-GCM`).
- **Key Exchange**: Ephemeral `X25519` Diffie-Hellman authenticated by `Ed25519` signatures.
- **Media Encryption**: `ChaCha20-Poly1305` AEAD with AAD binding, deterministic nonces, 128-packet sliding-window anti-replay protection, and `HKDF-SHA256` key rotation.
- **Peer Verification**: 60-digit `SafetyNumber` and short hex fingerprint (`TOFU` or `Strict Verified Only` policy).

### 3. Application-Layer Relays (Opt-In)
- **Disabled by default**: A device never relays traffic unless the user explicitly enables Relay Mode.
- **Opaque to E2EE**: Relay nodes enforce TTL/hop limits, deduplication, rate limits, and battery guards without access to plaintext audio.
- **Emergency Kill Switch**: Instant one-tap relay shutdown notifies neighbors immediately.

### 4. Audio Engine & UI
- **Native Opus 1.5.2**: Compiled from official Xiph.Org sources via NDK r28c with **16 KB (`0x4000`) ELF page alignment** for Android 15–17 devices (such as Samsung Galaxy S25), paired with adaptive bitrate control (AIMD), FEC/PLC, and an `AdaptiveJitterBuffer`.
- **Silent by Default**: Zero artificial modem sounds or fake Bluetooth beeps.
- **AMOLED Monochrome UI (`#000000`)**: Pure black monochrome Material 3 interface designed for 120 Hz and 60 Hz displays, with in-app animation controls (*Reduce Animations* and `OFF`/`SUBTLE`/`NORMAL` intensity) respecting Android's `ANIMATOR_DURATION_SCALE`.

---

## Physical & Technical Limitations

- **Range**: Bluetooth Classic RFCOMM range is physically bounded (~10 m indoors, varying by obstacles and OEM radios).
- **Multi-Hop Degradation**: Latency and packet loss increase with each relay hop; practical voice quality degrades beyond 2–3 hops.
- **BLE-Only Devices**: Cannot carry DialMesh voice streams (RFCOMM is required for voice).
- **OEM Background Restrictions**: Aggressive vendor battery managers may suspend background Bluetooth services unless the foreground service notification is kept active.
- **Audio Hardware Contention**: Local Bluetooth HFP headsets share 2.4 GHz radio bandwidth with RFCOMM; wired/earpiece/speakerphone routes provide the most stable RFCOMM throughput.

---

## Real-World Testing Status (Strict Transparency)

| Target / Scenario | Status | Details |
|---|---|---|
| **Automated Unit & Integration Suite** | **72 / 72 Passing** | Verified via `./gradlew assembleDebug testDebugUnitTest --console=plain` across all 11 modules (`0` failures). |
| **Samsung Galaxy S25 (Android 17) ↔ Xiaomi Redmi 13C (Android 15)** | **RFCOMM validated in v1.0; v3.0 pending physical re-test** | Physical discovery and Classic RFCOMM link were validated on v1.0. The v3.0 release preserves the underlying RFCOMM/Opus/E2EE protocol but has **not yet been physically tested on USB-connected devices**. |
| **3-Phone Physical Relay Topology (A ↔ B ↔ C)** | **Not yet physically tested** | Validated in automated multi-node integration tests (`CallModuleTest` TEST B/C/D); physical 3-phone field testing is pending. |

See [docs/TESTING_REPORT.md](docs/TESTING_REPORT.md) for the full test matrix.

---

## Experimental / Work-in-Progress Features

- **BLE GATT Signaling Interop**: Implemented and unit-tested, pending cross-OEM physical validation.
- **Multi-Hop Physical Relay Field Tuning**: Verified in simulated integration tests; real-world 3+ device RF tuning is ongoing.
- **Local LE Audio (LC3) Headset Routing**: Detection and routing support for API 33+ hardware; not used for peer-to-peer transport.

---

## Architecture (11 Strictly Acyclic Modules)

| Module | Responsibility |
|---|---|
| `:diagnostics` | Bounded ring-buffer logger, `LogSanitizer`, real-time telemetry collector |
| `:storage` | DataStore settings, `TrustedPeerStore`, `FilePeerLocalProfileStore` (favorites, local aliases, connection history) |
| `:protocol` | Binary wire framing, CRC32, anti-DoS framing, `AudioFrameHeader` (17 B), `DeduplicationCache`, `HopGuard` |
| `:codec` | Official Xiph Opus 1.5.2 (C++/JNI, 16 KB ELF aligned) + AIMD adaptive bitrate controller |
| `:audio` | `AudioRecord` (AEC/NS/AGC), low-latency `AudioTrack`, `AdaptiveJitterBuffer`, `AudioSessionManager`, `SoundNotificationPolicy` |
| `:security` | `Ed25519`, `AndroidKeyStore`, `X25519`, `ChaCha20-Poly1305`, 128-packet `ReplayWindow`, `HKDF-SHA256`, `SafetyNumber` |
| `:bluetooth` | `BluetoothConnectionManager` (RFCOMM), `AndroidBluetoothHardwareInspector`, `BleAdvertisingTransport`, `BleGattTransport`, `BluetoothTransportManager` |
| `:routing` | Loop-free multi-hop Mesh routing, direct-path preference, hysteresis |
| `:relay` | Opt-in E2EE-opaque relay engine, emergency kill switch |
| `:call` | `CallController`, encrypted bidirectional voice pipeline, `DialMeshForegroundService` |
| `:app` | Jetpack Compose AMOLED 3.0 UI, `MotionSystem`, `DiagnosticSelfTestRunner` (7 real self-tests) |

---

## Build & Test

**Requirements:** JDK 21, Android SDK (`compileSdk 36`, `minSdk 31`), NDK `28.2.13676358`, CMake `3.22.1`.

```bash
# Linux / macOS
./gradlew assembleDebug testDebugUnitTest --console=plain
```

```powershell
# Windows PowerShell
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain
```

---

## Documentation

- [Architecture Overview](docs/ARCHITECTURE.md)
- [Bluetooth Multi-Technology Design](docs/BLUETOOTH_TRANSPORTS.md)
- [Android & Hardware Compatibility Matrix](docs/COMPATIBILITY_MATRIX.md)
- [Android Permissions Audit (Zero Internet / Zero GPS)](docs/PERMISSIONS.md)
- [Binary Wire Protocol](docs/PROTOCOL.md)
- [Security & E2EE Design](docs/SECURITY.md)
- [Testing Report](docs/TESTING_REPORT.md)
- [Build & Install Guide](docs/BUILD_AND_INSTALL.md)
- [Known Limitations](docs/KNOWN_LIMITATIONS.md)
- [Third-Party Notices](THIRD_PARTY_NOTICES.md)
- [Contributing Guide](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)
- [Changelog](CHANGELOG.md)

---

## License & Ownership

Copyright © 2026 **MarceloupOff**.

DialMesh is open-source software licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) for full terms. You retain copyright ownership (`Copyright 2026 MarceloupOff`), and all third-party dependency attributions are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
