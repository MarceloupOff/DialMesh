# Third-Party Notices

DialMesh incorporates or depends on the following third-party open-source components. All copyrights and license terms remain the property of their respective authors.

---

## Bundled Native Sources

### Opus Audio Codec (`1.5.2`)
- **Location**: `codec/third_party/opus-1.5.2/`
- **License**: BSD 3-Clause License + Royalty-Free Patent Licenses (see `codec/third_party/opus-1.5.2/COPYING`)
- **Copyright**: Copyright 2001–2023 Xiph.Org, Skype Limited, Octasic, Jean-Marc Valin, Timothy B. Terriberry, CSIRO, Gregory Maxwell, Mark Borgerding, Erik de Castro Lopo, Mozilla, Amazon.
- **Patent Disclosures**: https://datatracker.ietf.org/ipr/1524/

---

## Runtime Dependencies (Gradle)

| Library | Version | License |
|---|---|---|
| Kotlin Standard Library, Coroutines, Serialization | `2.3.20` / `1.10.2` / `1.10.0` | Apache License 2.0 |
| AndroidX Core, Activity, Lifecycle, Navigation, DataStore, Compose (BOM) | BOM `2026.03.01` | Apache License 2.0 |
| Square Okio (`com.squareup.okio:okio`) | `3.9.1` | Apache License 2.0 |
| Google Tink Android (`com.google.crypto.tink:tink-android`) | `1.20.0` | Apache License 2.0 |
| Bouncy Castle Provider (`org.bouncycastle:bcprov-jdk18on`) | `1.80` | MIT License (Bouncy Castle License) |

---

## Build & Test Dependencies (Not Shipped in Release Binaries)

| Library | Version | License |
|---|---|---|
| Android Gradle Plugin (`com.android.application` / `library`) | `9.0.1` | Apache License 2.0 |
| JUnit 4 (`junit:junit`) | `4.13.2` | Eclipse Public License 1.0 |
| Robolectric (`org.robolectric:robolectric`) | `4.16.1` | MIT License |
| AndroidX Test / Espresso | `1.7.0` / `3.7.0` | Apache License 2.0 |
