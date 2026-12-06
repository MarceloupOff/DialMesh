# DialMesh — Public Launch Kit & License Decision Guide

> **Positioning:** *"Private communication. Without the Internet."*
>
> **Commitment:** DialMesh is free for users — no mandatory subscription, no forced ads, and no paywall on core communication features.

---

## 1. GitHub Repository Metadata

- **Description (concise, < 120 chars):**
  `Private communication. Without the Internet. Native offline E2EE Bluetooth voice calls for Android (Opus + Compose).`
- **Recommended Topics:**
  `android`, `kotlin`, `jetpack-compose`, `bluetooth`, `rfcomm`, `ble`, `opus`, `e2ee`, `offline-first`, `privacy`, `voice-calls`, `mesh-networking`, `amoled`, `open-source`

---

## 2. Official Presentation (English)

**DialMesh — Private communication. Without the Internet.**

DialMesh is a native Android application built in Kotlin, Jetpack Compose, and C++/JNI (Opus 1.5.2) that enables end-to-end encrypted voice calls exclusively over Bluetooth — without Internet, Wi-Fi, cellular service, SIM cards, or central servers.

- **Real-Time Voice over Bluetooth Classic (RFCOMM):** Direct peer-to-peer voice streams encoded with native Opus 1.5.2 (16 KB ELF-aligned for Android 15–17).
- **BLE for Discovery & Signaling Only:** Low-energy advertising (8-byte non-sensitive payload) and GATT metadata/signaling. DialMesh is not Bluetooth SIG Mesh and never advertises BLE-only devices as voice-capable.
- **End-to-End Encrypted by Design:** `Ed25519` identities in `AndroidKeyStore`, ephemeral `X25519` key exchange, `ChaCha20-Poly1305` AEAD, 128-packet anti-replay window, `HKDF-SHA256` key rotation, and 60-digit `SafetyNumber` verification.
- **Voluntary Application-Layer Relays:** Disabled by default (`opt-in`), E2EE-opaque, with an instant kill switch.
- **Strict Minimal Permissions:** Zero `INTERNET` permission, zero GPS/location permissions, silent by default, pure AMOLED monochrome (`#000000`) interface designed for 120 Hz and 60 Hz screens.

---

## 3. Présentation officielle (Français)

**DialMesh — La communication privée. Sans Internet.**

DialMesh est une application Android native (Kotlin, Jetpack Compose, C++/JNI Opus 1.5.2) dédiée aux appels vocaux chiffrés de bout en bout exclusivement par Bluetooth — sans Internet, sans Wi-Fi, sans réseau mobile, sans carte SIM et sans serveur central.

- **Voix temps réel sur Bluetooth Classic (RFCOMM)** : encodage natif Opus 1.5.2 (aligné 16 Ko pour Android 15–17) avec tampon de gigue adaptatif et contrôle de débit AIMD.
- **BLE pour la découverte et la signalisation uniquement** : annonces compactes de 8 octets sans donnée sensible et GATT limité à la signalisation (DialMesh n'est pas Bluetooth Mesh SIG).
- **Chiffrement E2EE complet** : `Ed25519`, `X25519`, `ChaCha20-Poly1305`, anti-rejeu 128 paquets, rotation `HKDF-SHA256` et vérification d'empreinte `SafetyNumber`.
- **Relais applicatifs volontaires** : désactivés par défaut, opaques au chiffrement E2EE, avec bouton d'arrêt d'urgence.
- **Gratuit, sans abonnement obligatoire, sans publicité, zéro permission `INTERNET` et zéro GPS**, dans une interface AMOLED monochrome (`#000000`) fluide 120 Hz / 60 Hz.

---

## 4. Launch Post (Android & Open-Source Communities)

**Title:** DialMesh 3.0 — Offline E2EE Bluetooth Voice Calls for Android (Zero Internet, Zero GPS, Native Opus 1.5.2, AMOLED Compose)

Hi everyone,

I'm sharing **DialMesh** — a native Android app built around a simple goal: **private communication, without the Internet**.

DialMesh lets nearby Android phones make end-to-end encrypted voice calls using **Bluetooth Classic (RFCOMM)** for real-time Opus 1.5.2 audio and **BLE (Advertising + GATT)** strictly for low-power discovery and non-voice signaling. It requests **zero `INTERNET` permission** and **zero location/GPS permissions** (`minSdk 31`, `neverForLocation`).

**Key highlights:**
- **11-module acyclic Kotlin + C++/JNI architecture** with official Xiph Opus 1.5.2 compiled with 16 KB ELF alignment (`0x4000`) for Android 15–17 devices.
- **E2EE:** `Ed25519` + `X25519` + `ChaCha20-Poly1305` + 128-packet anti-replay + `SafetyNumber` verification.
- **Opt-in application-layer relays:** Disabled by default, opaque to E2EE, with an instant kill switch (note: custom RFCOMM routing, not Bluetooth SIG Mesh).
- **Honest diagnostics:** 7 real executable self-tests (Bluetooth, Discovery, Transport, Connection, Local Opus Audio, E2EE Crypto, Routing) — never simulates fake connections.
- **AMOLED Monochrome UI (`#000000`)** tuned for 120 Hz / 60 Hz with in-app motion controls and silent-by-default audio policy.
- **72/72 automated unit & integration tests passing** across all 11 modules.

**Honest hardware status:** Classic RFCOMM discovery and linking were physically validated in v1.0 between a Samsung Galaxy S25 (Android 17) and a Xiaomi Redmi 13C (Android 15). The v3.0 release preserves the underlying protocol and is ready for community multi-device and 3-phone relay field testing.

DialMesh is free for users (no paywalls, no ads, no accounts). Feedback, compatibility reports, and PRs are very welcome!

---

## 5. Realistic Roadmap

1. **v3.0 Field Validation**: Re-verify all 10 physical scenarios on Samsung Galaxy S25 ↔ Xiaomi Redmi 13C and collect community OEM compatibility reports (Pixel, OnePlus, Nothing, Motorola, Xiaomi, Samsung).
2. **v3.1 Multi-Hop Physical Relay Tuning**: Field-test 3-phone topologies (`A ↔ B ↔ C`), tune adaptive bitrate & reconnect hysteresis under real RF contention, and publish signed reproducible release APKs (with R8 + ABI splits).
3. **v3.2 UX & Accessibility Polish**: TalkBack audit, quick-tile toggle for opt-in Relay Mode, QR code scan/display for offline `SafetyNumber` verification (no camera permission unless opt-in).
4. **v3.3 Transport Research**: Evaluate Android Bluetooth LE Audio / ISO channels only if/when Android exposes stable bidirectional peer-to-peer APIs across mainstream chipsets.

---

## 6. License Comparison — Apache License 2.0 vs GNU GPL v3

### Dependency Compatibility Check (Verified)
All runtime dependencies of DialMesh (`Kotlin`, `AndroidX`, `Okio`, `Google Tink` = **Apache 2.0**; `Bouncy Castle` = **MIT**; bundled `Xiph Opus 1.5.2` = **BSD 3-Clause + royalty-free patent grants**) are **100% compatible** with **both Apache License 2.0 and GNU GPL v3**. *(JUnit 4 under EPL 1.0 is test-only and never shipped in the APK.)*

### Side-by-Side Impact Matrix

| Criterion | Apache License 2.0 (Permissive) | GNU GPL v3 (Strong Copyleft) |
|---|---|---|
| **Contributions** | Low friction for individual & corporate contributors; explicit CLA-like patent grant built into the license. | Strong appeal to privacy/FOSS purists; contributors know their work cannot be closed-sourced. |
| **Forks** | Anyone can fork and re-license modifications as closed-source / proprietary. | Any distributed fork **must** remain open-source under GPLv3 with full source code disclosure. |
| **Distributed Modifications** | Redistributors only need to keep copyright notices, `NOTICE`/license text, and state significant changes; source code disclosure is **not** required. | Redistributors **must** provide complete corresponding source code under GPLv3 (prevents closed-source clones with ads/trackers). |
| **Commercial Use** | Allowed freely, including embedding DialMesh inside proprietary commercial products. | Allowed, **only** if the resulting distributed product is also licensed under GPLv3. |
| **Patents** | Explicit patent grant + defensive patent retaliation clause. | Explicit patent grant + strong anti-patent / anti-tivoization protections. |
| **Future Partnerships** | Easier for hardware OEMs or enterprise partners who want to integrate DialMesh into closed-source stacks. | Protects the project's free/open mission against proprietary capture; partnerships remain possible via open-source collaboration or dual licensing (if maintainer holds copyright/CLA). |

> **Status:** No `LICENSE` file has been created yet. Waiting for explicit maintainer selection between **Apache License 2.0** and **GNU GPL v3**.
