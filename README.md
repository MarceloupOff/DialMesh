<div align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="DialMesh Icon" width="112" />
  <h1>DialMesh</h1>
  <p><strong>Private voice calls, messaging, voice notes &amp; photos. 100% offline over Bluetooth.</strong></p>

  <p>
    <a href="https://github.com/MarceloupOff/DialMesh/releases/latest"><img src="https://img.shields.io/github/v/release/MarceloupOff/DialMesh?label=Download&color=0A84FF&style=for-the-badge" alt="Download Latest Release" /></a>
    <a href="https://github.com/MarceloupOff/DialMesh/actions"><img src="https://img.shields.io/github/actions/workflow/status/MarceloupOff/DialMesh/android-ci.yml?label=Android%20CI&style=for-the-badge" alt="Android CI" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg?style=for-the-badge" alt="Apache 2.0 License" /></a>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Android-12%2B%20(API%2031)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 12+" />
    <img src="https://img.shields.io/badge/Languages-16%20Auto-blueviolet?style=flat-square" alt="16 Languages" />
    <img src="https://img.shields.io/badge/Internet%20%2F%20GPS-Zero%20Permissions-success?style=flat-square" alt="Zero Internet / Zero GPS" />
    <img src="https://img.shields.io/badge/E2EE-X25519%20%2B%20ChaCha20--Poly1305-informational?style=flat-square" alt="E2EE" />
  </p>

  <h3>
    <a href="https://github.com/MarceloupOff/DialMesh/releases/latest">⬇️ Download Latest APK (v4.0.0)</a>
  </h3>
</div>

---

DialMesh is a native Android communication app built with **Kotlin**, **Jetpack Compose**, and **native C++/JNI Opus 1.5.2**, designed for **100% offline, peer-to-peer end-to-end encrypted voice calls, text messaging, voice notes, and compressed photo sharing over Bluetooth** — with **no Internet, no Wi-Fi, no cellular network, no SIM card, no GPS/location, and no central server**.

> **Free & Open Source:** DialMesh is free to use — no subscriptions, no ads, no tracking, and no cloud backend.

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/1_messages.png" alt="Messages" width="23%" />
  <img src="docs/screenshots/2_contacts.png" alt="Contacts" width="23%" />
  <img src="docs/screenshots/3_calls.png" alt="Calls" width="23%" />
  <img src="docs/screenshots/4_settings.png" alt="Settings" width="23%" />
</p>

---

## Install & Auto-Update

### Direct APK Download
1. Download the latest APK from [GitHub Releases](https://github.com/MarceloupOff/DialMesh/releases/latest).
2. Install on any **Android 12+ (API 31+)** device.

### Auto-Update with Obtainium
You can get automatic updates directly from GitHub Releases using [Obtainium](https://github.com/ImranR98/Obtainium):
1. Open **Obtainium** → tap **Add App**.
2. Paste `https://github.com/MarceloupOff/DialMesh` and tap **Add**.

---

## Key Features (v4.0.0)

- **Real-Time Encrypted Voice Calls**: Full-duplex voice over **Bluetooth Classic (BR/EDR RFCOMM)** powered by native **Opus 1.5.2** (16 KB ELF page-aligned for Android 15–17), with adaptive bitrate control (AIMD), FEC/PLC, and an `AdaptiveJitterBuffer`.
- **Offline E2EE Messaging, Voice Notes & Compressed Photos**: Peer-to-peer encrypted text messages, compact AAC voice notes (up to 20s), and compressed WebP images over RFCOMM with persistent offline queueing, automatic delivery upon reconnection, and verified `DELIVERED` / `READ` receipts.
- **Message Notifications & Direct Reply**: Android `MessagingStyle` notifications for incoming messages with tap-to-open conversation and inline direct reply.
- **16-Language Automatic Localization**: Follows your Android system language automatically (English default, French, Spanish, German, Italian, Portuguese, Dutch, Polish, Russian, Ukrainian, Turkish, Arabic, Hindi, Simplified Chinese, Japanese, Korean).
- **Bluetooth Low Energy Discovery**: Compact, non-sensitive **BLE Advertising & GATT** discovery for nearby devices (voice traffic always travels over Classic RFCOMM; BLE-only devices are never advertised as voice-ready).
- **End-to-End Encryption (E2EE)**:
  - **Identity**: `Ed25519` long-term keys protected via `AndroidKeyStore` (`AES-256-GCM`).
  - **Key Exchange**: Ephemeral `X25519` Diffie-Hellman authenticated by `Ed25519` signatures.
  - **Media & Message Encryption**: `ChaCha20-Poly1305` AEAD with AAD binding, deterministic nonces, 128-packet sliding-window anti-replay protection, and `HKDF-SHA256` key rotation.
  - **Peer Verification**: 60-digit `SafetyNumber` and short hex fingerprint (`Automatic` or `Verified Contacts Only` policy).
- **Liquid Glass Interface**:
  - Translucent dark Liquid Glass aesthetic with bundled variable typography, full edge-to-edge rendering, and an adaptive sapphire-blue launcher icon.
  - Smooth 120 Hz **3-tab swipe navigation** (**Messages**, **Contacts**, **Calls**) with a floating frosted-glass bottom bar.
  - **Automatic System Bluetooth Name**: Uses your device's system Bluetooth name automatically so nearby contacts can recognize you immediately.
- **Zero Internet / Zero Location Permissions**: No `INTERNET` permission, no GPS/location permission, silent by default (no synthetic modem beeps).

---

## How DialMesh Works

### 1. Bluetooth Transport Architecture
DialMesh separates transport roles cleanly to maximize reliability across Android devices:

- **Voice & Messaging Transport — Bluetooth Classic BR/EDR (`RFCOMM`)**: Real-time voice frames and encrypted text messages travel over Bluetooth Classic RFCOMM sockets using a custom binary framing protocol with CRC32 validation and anti-DoS bounds.
- **Discovery & Signaling — Bluetooth Low Energy (`BLE`)**:
  - **BLE Advertising & Scanning** broadcast a compact, non-sensitive 8-byte payload (format version, capability mask, 4-byte public NodeId prefix, active/max RFCOMM slots — zero private keys, zero audio).
  - **BLE GATT Client & Server** exchange public identity summaries and bounded non-voice signaling (`<= 512 bytes`).
- **Not Bluetooth Mesh (SIG)**: DialMesh does **not** implement the Bluetooth SIG Mesh profile (designed for low-bandwidth IoT rather than real-time voice).

### 2. Audio Engine
- **Native Opus 1.5.2**: Compiled from official Xiph.Org sources via NDK `28.2.13676358` with **16 KB (`0x4000`) ELF page alignment** for modern Android 15–17 devices (including Samsung Galaxy S25).
- **Voice Processing**: Hardware `AudioRecord` (AEC/NS/AGC) paired with low-latency `AudioTrack` and adaptive jitter buffering.

---

## Physical & Technical Limitations

- **Range**: Bluetooth Classic RFCOMM range is physically bounded (~10 m indoors, varying by obstacles and OEM radios).
- **BLE-Only Devices**: Cannot carry DialMesh voice streams (Bluetooth Classic RFCOMM is required for voice).
- **OEM Background Restrictions**: Aggressive vendor battery managers may suspend background Bluetooth services unless the foreground service notification is kept active.
- **Audio Hardware Contention**: Local Bluetooth HFP headsets share 2.4 GHz radio bandwidth with RFCOMM; wired, earpiece, or speakerphone routes provide the most stable RFCOMM throughput.

---

## Automated Verification Status

| Target / Suite | Status | Details |
|---|---|---|
| **GitHub Actions CI (`Android CI`)** | **65 / 65 Passing** | Verified via `./gradlew assembleDebug testDebugUnitTest --console=plain` across all 10 modules (`0` failures, `0` skipped). |
| **Optimized Release APK** | **~15 MB** | Built with R8 minification & resource shrinking (`assembleRelease`), 16 KB ELF aligned (`arm64-v8a` + `x86_64`). |

See [docs/TESTING_REPORT.md](docs/TESTING_REPORT.md) for the full test matrix.

---

## Architecture (10 Strictly Acyclic Modules)

| Module | Responsibility |
|---|---|
| `:diagnostics` | Bounded ring-buffer logger, `LogSanitizer`, `LinkMetricsSnapshot` |
| `:storage` | DataStore settings, `TrustedPeerStore`, `FilePeerLocalProfileStore` (favorites, local aliases, connection history) |
| `:protocol` | Binary wire framing, CRC32, anti-DoS framing, `AudioFrameHeader` (17 B), `DeduplicationCache`, `HopGuard` |
| `:codec` | Official Xiph Opus 1.5.2 (C++/JNI, 16 KB ELF aligned) + AIMD adaptive bitrate controller |
| `:audio` | `AudioRecord` (AEC/NS/AGC), low-latency `AudioTrack`, `AdaptiveJitterBuffer`, `AudioSessionManager`, `SoundNotificationPolicy` |
| `:security` | `Ed25519`, `AndroidKeyStore`, `X25519`, `ChaCha20-Poly1305`, 128-packet `ReplayWindow`, `HKDF-SHA256`, `SafetyNumber` |
| `:bluetooth` | `BluetoothConnectionManager` (RFCOMM), `AndroidBluetoothHardwareInspector`, `BleAdvertisingTransport`, `BleGattTransport`, `BluetoothTransportManager` |
| `:call` | `CallController`, encrypted bidirectional voice pipeline, `DialMeshForegroundService` |
| `:messaging` | `MessagingEngine`, E2EE offline message queue, automatic RFCOMM reconnect flush, signed `DELIVERED` / `READ` receipts |
| `:app` | Jetpack Compose Liquid Glass UI, 3-tab 120 Hz swipe navigation, `MainViewModel`, `DialMeshContainer` |

---

## Build & Test

**Requirements:** JDK 21, Android SDK (`compileSdk 36`, `minSdk 31`), NDK `28.2.13676358`, CMake `3.22.1`.

```bash
# Linux / macOS
./gradlew assembleDebug testDebugUnitTest --console=plain
./gradlew :app:assembleRelease --console=plain
```

```powershell
# Windows PowerShell
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain --no-daemon
.\gradlew.bat :app:assembleRelease --console=plain --no-daemon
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

DialMesh is open-source software licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) for full terms. All third-party dependency attributions are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

## Official Signing Fingerprint

Official DialMesh APKs distributed by **MarceloupOff** are signed with an RSA 4096-bit release key. You can verify any downloaded APK against this SHA-256 certificate fingerprint:

```text
SHA-256: C4:1A:CA:33:80:65:C4:E9:8F:50:BE:FC:96:68:6B:76:2A:CC:E1:02:C4:62:ED:17:B2:D6:86:EF:DE:95:B4:82
```
