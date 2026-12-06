# DialMesh 2.1 — Communication Vocale Autonome Multi-Technologies Bluetooth

**DialMesh 2.1** est une application Android native (Kotlin, Jetpack Compose Material 3 **AMOLED Monochrome**, C++/JNI Opus 1.5.2) permettant des appels vocaux chiffrés de bout en bout (E2EE) **100 % hors ligne** — sans Internet, sans Wi-Fi, sans réseau mobile, sans carte SIM et sans serveur central.

---

## Nouveautés majeures de DialMesh 2.1

1. **Esthétique AMOLED Monochrome pur (`#000000`) & Fluid Motion** : fond noir pur `#000000`, cartes `#0A0A0A`, surfaces `#111111`, bordures `#242424`, texte `#FFFFFF` / `#A0A0A0`, zéro accent coloré ; transitions fluides Jetpack Compose (`AnimatedContent`, `AnimatedVisibility`, `animateContentSize`), animations Bluetooth pilotées par les états réels (balayage radar circulaire monochrome, connexion, flux relais, avatar d'appel réactif à l'audio réel) et respect automatique du réglage système de réduction des animations.
2. **Architecture Bluetooth multi-technologies (`BluetoothTransportManager`)** :
   - **Bluetooth Classic BR/EDR (`RFCOMM`)** : préservé intégralement comme transport vocal principal (validé physiquement en v1.0 entre Samsung Galaxy S25 et Xiaomi Redmi 13C).
   - **BLE Advertising & Scanning** : découverte basse consommation avec charge utile compacte non sensible (8 octets, zéro clé privée).
   - **BLE GATT Client & Server** : service DialMesh v2 versionné (Identité publique, Capacités, Signalisation non vocale, Statut).
   - **Détection Dual Mode automatique** : distingue `Dual Mode (Classic + BLE)`, `Classic uniquement` et `BLE uniquement` (les appareils BLE uniquement ne sont jamais annoncés comme compatibles voix).
   - **Écran dédié Technologies Bluetooth** : affiche le statut réel (`Disponible`, `Non pris en charge`, `Désactivé`, `Autorisation manquante`, `Erreur`, `Connecté`) de Classic, RFCOMM, BLE, GATT Client/Server, Advertising, Bluetooth Mesh (SIG), A2DP, HFP et LE Audio (LC3).
3. **Politique sonore stricte** : suppression totale des sons de modem 56K et absence de faux bips Bluetooth ; application silencieuse par défaut (`SoundNotificationPolicy`).
4. **Optimisation Audio & Diagnostics professionnels** : séparation stricte entre transport RFCOMM et périphériques audio locaux (écouteur, haut-parleur, USB-C, casque Bluetooth HFP / LE Audio), télémétrie Opus temps réel (latence, jitter, pertes, débit, FEC/PLC) et export de rapport anonymisé.

---

## Architecture (11 modules sans dépendance circulaire)

- `:diagnostics` — Journal circulaire borné, `LogSanitizer`, télémétrie temps réel.
- `:storage` — DataStore (`ThemeMode`, haptique, silencieux par défaut, mode relais `false` par défaut), pairs de confiance.
- `:protocol` — Trames binaires v1, CRC32, framing anti-DoS, `AudioFrameHeader` 17 B, déduplication & garde TTL.
- `:codec` — Sources officielles Xiph **Opus 1.5.2** compilées via NDK r28c en `libdialmesh_opus.so` **aligné 16 Ko (`0x4000`)** pour Android 15–17 / Galaxy S25 + contrôleur adaptatif AIMD.
- `:audio` — `AudioRecord` (AEC/NS/AGC), `AudioTrack` basse latence, `AdaptiveJitterBuffer`, `AudioSessionManager` (API 31+ / LE Audio API 33+), `SoundNotificationPolicy`.
- `:security` — `Ed25519`, `AndroidKeyStore` AES-256-GCM, handshake `X25519`, `ChaCha20-Poly1305` E2EE, anti-rejeu 128 paquets, rotation de clés `HKDF-SHA256`, `SafetyNumber` 60 chiffres.
- `:bluetooth` — `BluetoothConnectionManager` (RFCOMM), `AndroidBluetoothHardwareInspector`, `BleAdvertisingTransport`, `BleGattTransport`, `ClassicRfcommTransport`, `BluetoothTransportManager`.
- `:routing` — Routage Mesh multi-sauts sans boucle, préférence chemin direct, hystérésis + confirmation.
- `:relay` — Relais volontaire opt-in, opaque au chiffrement E2EE, bouton d'arrêt immédiat.
- `:call` — `CallController`, pipeline vocal bidirectionnel chiffré, `DialMeshForegroundService` Android 14–16.
- `:app` — Application Material 3 / One UI (7 écrans : Accueil, Réseau, Bluetooth, Appel, Relais, Diagnostic, Paramètres).

---

## Compilation & APK

```powershell
cd C:\DialMesh
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain
```

- **APK Debug généré** : `C:\DialMesh\app\build\outputs\apk\debug\app-debug.apk`
- **Installation sur Samsung Galaxy S25 / Xiaomi Redmi 13C** :
  ```powershell
  adb install -r C:\DialMesh\app\build\outputs\apk\debug\app-debug.apk
  ```

---

## Documentation complète

- [Architecture détaillée](docs/ARCHITECTURE.md)
- [Architecture Multi-Technologies Bluetooth](docs/BLUETOOTH_TRANSPORTS.md)
- [Tableau de Compatibilité Android & Matériel](docs/COMPATIBILITY_MATRIX.md)
- [Audit des Permissions Android](docs/PERMISSIONS.md)
- [Protocole binaire DialMesh](docs/PROTOCOL.md)
- [Sécurité & Chiffrement E2EE](docs/SECURITY.md)
- [Compilation & Installation](docs/BUILD_AND_INSTALL.md)
- [Rapport de Tests](docs/TESTING_REPORT.md)
- [Guide de test sur 2 téléphones (S25 ↔ Redmi 13C)](docs/TESTING_TWO_PHONES.md)
- [Guide de test sur 3 téléphones (Relais Mesh)](docs/TESTING_THREE_PHONES.md)
- [Limitations connues](docs/KNOWN_LIMITATIONS.md)
