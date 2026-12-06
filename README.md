# DialMesh 3.0 — Communication Vocale Autonome Bluetooth (AMOLED Monochrome)

**DialMesh 3.0** (`3.0.0`, `versionCode = 4`) est une application Android native (Kotlin, Jetpack Compose Material 3 **AMOLED Monochrome**, C++/JNI Opus 1.5.2 aligné 16 Ko) permettant des appels vocaux chiffrés de bout en bout (E2EE) **100 % hors ligne** — sans Internet, sans Wi-Fi, sans réseau mobile, sans carte SIM et sans serveur central.

---

## Nouveautés majeures de DialMesh 3.0

1. **Identité visuelle AMOLED 3.0 strictement monochrome** :
   - Palette pur noir et niveaux de gris sans aucun accent coloré ni dégradé : Noir AMOLED `#000000`, Noir secondaire `#080808`, Cartes `#101010`, Surfaces `#171717`, Bordures `#252525`, Blanc `#FFFFFF`, Gris clair `#BDBDBD`, Gris secondaire `#858585`.
2. **Fluidité 120 Hz & 60 Hz (`MotionSystem`)** :
   - Animations fluides à ressorts amortis (`Spring`), transitions adaptées, contrôle complet dans l'application (*Réduire les animations* + intensité `OFF` / `SUBTLE` / `NORMAL`) combiné au réglage système Android `ANIMATOR_DURATION_SCALE`.
   - Navigation adaptative à **6 sections principales** (*Accueil*, *Appareils*, *Appels*, *Relais*, *Diagnostics*, *Paramètres*) avec `NavigationBar` (< 600 dp) ou `NavigationRail` (≥ 600 dp), conservation d'état par onglet (`rememberSaveableStateHolder`), gestion cohérente du bouton retour (`BackHandler`), et page dédiée *Technologies Bluetooth*.
3. **Gestion avancée des appareils (`PeerLocalProfileStore`)** :
   - Filtres instantanés (`Tous`, `Favoris`, `Connectés`, `Détectés`), différenciation claire des états (`Connecté`, `Connexion…`, `Associé`, `Détecté`, `Déconnecté`, `Non disponible`, `Via relais`, `BLE Signalisation`).
   - Renommage local d'un appareil (`RenamePeerAliasDialog`), gestion des favoris, dernière connexion, historique persistant des connexions (JSON atomique borné) et option contrôlable de reconnexion automatique (`autoReconnectEnabled`).
4. **Centre de diagnostics professionnels & 7 auto-tests réels (`DiagnosticSelfTestRunner`)** :
   - État système complet (version DialMesh 3.0, version Android, modèle, compatibilité Bluetooth, détail des permissions, transport, audio, cryptographie, routage, connexions actives, erreurs récentes).
   - **7 tests réellement exécutés à la demande** : Disponibilité Bluetooth, Découverte, Transport, Connexion (retourne honnêtement `Non testé` si aucun appareil connecté), Audio local (cycle réel Opus 20 ms), Chiffrement E2EE (`Ed25519`/`X25519`/`HKDF`/`ChaCha20-Poly1305`/`ReplayWindow`) et Routage Mesh (`HopGuard`/`DeduplicationCache`), avec export de rapport anonymisé.
5. **Architecture Bluetooth multi-technologies & politique audio silencieuse préservées** :
   - **Bluetooth Classic BR/EDR (`RFCOMM`)** : transport vocal principal (validé physiquement sur Galaxy S25 ↔ Redmi 13C en v1.0).
   - **BLE Advertising & GATT Client/Server** : découverte basse consommation, détection Dual Mode et signalisation non vocale.
   - Zéro son de modem 56K, zéro bip artificiel, silencieux par défaut (`SoundNotificationPolicy`), zéro permission `INTERNET` ou GPS/localisation.

---

## Architecture (11 modules sans dépendance circulaire)

- `:diagnostics` — Journal circulaire borné, `LogSanitizer`, télémétrie temps réel.
- `:storage` — DataStore (`DialMeshSettings` incluant `AnimationIntensity`, `reduceAnimationsOverride`, `autoReconnectEnabled`), `TrustedPeerStore`, `FilePeerLocalProfileStore` (favoris, alias locaux, historique des connexions).
- `:protocol` — Trames binaires v1, CRC32, framing anti-DoS, `AudioFrameHeader` 17 B, `DeduplicationCache`, `HopGuard`.
- `:codec` — Sources officielles Xiph **Opus 1.5.2** compilées via NDK r28c en `libdialmesh_opus.so` **aligné 16 Ko (`0x4000`)** pour Android 15–17 / Galaxy S25 + contrôleur adaptatif AIMD.
- `:audio` — `AudioRecord` (AEC/NS/AGC), `AudioTrack` basse latence, `AdaptiveJitterBuffer`, `AudioSessionManager` (API 31+ / LE Audio API 33+), `SoundNotificationPolicy`.
- `:security` — `Ed25519`, `AndroidKeyStore` AES-256-GCM, handshake `X25519`, `ChaCha20-Poly1305` E2EE, `ReplayWindow` 128 paquets, rotation `HKDF-SHA256`, `SafetyNumber` 60 chiffres.
- `:bluetooth` — `BluetoothConnectionManager` (RFCOMM), `AndroidBluetoothHardwareInspector`, `BleAdvertisingTransport`, `BleGattTransport`, `ClassicRfcommTransport`, `BluetoothTransportManager`.
- `:routing` — Routage Mesh multi-sauts sans boucle, préférence chemin direct, hystérésis + confirmation.
- `:relay` — Relais volontaire opt-in (`false` par défaut), opaque au chiffrement E2EE, arrêt d'urgence immédiat.
- `:call` — `CallController`, pipeline vocal bidirectionnel chiffré, `DialMeshForegroundService` Android 14–16.
- `:app` — Application Jetpack Compose AMOLED 3.0 (`6` sections principales + `Technologies Bluetooth`), `DiagnosticSelfTestRunner`, `MotionSystem`.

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
