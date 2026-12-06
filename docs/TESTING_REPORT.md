# Rapport de Tests — DialMesh 3.0 (`3.0.0`, `versionCode = 4`)

## 1. Tests logiciels automatisés (exécutés et vérifiés)

Commande exécutée :
```powershell
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain
```

**Résultat global** : **72 / 72 tests réussis** (`0` échec, `0` erreur, `0` ignoré).

| Module | Suite de tests | Tests | Résultat | Couverture vérifiée |
|---|---|---:|---|---|
| `:diagnostics` | `DiagnosticsModuleTest` | 5 | Réussi | Ring-buffer borné, concurrence, anonymisation (`LogSanitizer`), collecteur de métriques. |
| `:storage` | `StorageModuleTest` | 5 | Réussi | DataStore Robolectric (incl. `reduceAnimationsOverride`, `animationIntensity`, `autoReconnectEnabled`), défauts stricts (`relayModeEnabled=false`, `soundNotificationsEnabled=false`), `FilePeerLocalProfileStore` (favoris, alias locaux, historique borné). |
| `:protocol` | `ProtocolModuleTest` | 6 | Réussi | Encodage/décodage binaire, CRC32, rejet trames corrompues/surdimensionnées, framing anti-OOM, déduplication, TTL. |
| `:security` | `SecurityModuleTest` | 9 | Réussi | Identité `Ed25519`, stockage chiffré, handshake `A↔B↔C`, rejet MITM/spoofing, `TOFU`/`Strict`/KeyMismatch, AEAD + AAD tamper, anti-rejeu 128 paquets, rotation `HKDF-SHA256`, rate-limiter. |
| `:codec` | `CodecModuleTest` | 6 | Réussi | `OpusConfig`, `AdaptiveBitrateController` AIMD, encodage/décodage/FEC/PLC, fermeture sécurisée. |
| `:audio` | `AudioModuleTest`, `AdaptiveJitterBufferTest`, `SilentSoundPolicyTest` | 11 | Réussi | `AdaptiveJitterBuffer` (réordonnancement, doublons, overflow, PLC/FEC), focus/routage audio (incl. `BLUETOOTH_LE_AUDIO`), politique sonore silencieuse par défaut (zéro son modem 56K / faux bip). |
| `:bluetooth` | `BluetoothModuleTest`, `BluetoothMultiTechTest` | 11 | Réussi | RFCOMM `HELLO` + `cancelDiscovery()` + reconnexion backoff ; BLE ADV 8 octets non sensibles ; détection Dual Mode ; sélection `BluetoothTransportManager` ; blocage voix BLE-only ; GATT signalisation uniquement. |
| `:routing` | `RoutingModuleTest` | 4 | Réussi | Préférence chemin direct 1-saut, hystérésis + confirmation, prévention boucle `A-B-C-A`, découverte 3 nœuds et failover 4 nœuds. |
| `:relay` | `RelayModuleTest` | 4 | Réussi | Consentement `false` par défaut, opacité E2EE bit-à-bit `A→B→C`, kill switch immédiat, dédup/TTL/rate-limit/batterie critique. |
| `:call` | `CallModuleTest` | 5 | Réussi | `ForegroundServiceTypeResolver` Android 14+, **TEST A** (2 téléphones direct), **TEST B** (3 téléphones relayé), **TEST C** (perte relais B + failover D), **TEST D** (réseau instable 18% pertes + gigue). |
| `:app` | `AppModuleTest` | 6 | Réussi | Manifeste sans `INTERNET` ni localisation, zéro appareil fictif, 6 sections principales + `BackHandler` cohérent, persistance réglages v3.0, favoris/renommage/historique, exécution des 7 auto-tests réels (`CONNECTION` honnêtement `NOT_TESTED` sans pair connecté), audit strict palette AMOLED 3.0 (`#000000`, `#080808`, `#101010`, `#171717`, `#252525`, `#FFFFFF`, `#BDBDBD`, `#858585`, `R == G == B`). |

---

## 2. Vérifications statiques et binaire APK

- **APK** : `C:\DialMesh\app\build\outputs\apk\debug\app-debug.apk`
- **Version** : `versionName='3.0.0'`, `versionCode='4'`, `minSdkVersion='31'`, `targetSdkVersion='36'`
- **Taille** : `80 079 887` octets (`76,37 Mo`)
- **SHA-256** : `24F52CC132E921E093FA0205037CEB99C1231852FC481F59C3AE1FBADF9D5874`
- **Audit des permissions (`aapt2 dump permissions`)** : **0** permission `INTERNET`, **0** permission `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`, `BLUETOOTH_SCAN` annotée `neverForLocation`.
- **Alignement ELF 16 Ko (`llvm-readelf -l`)** : tous les segments `LOAD` de `libdialmesh_opus.so` (`arm64-v8a` et `x86_64`) sont alignés sur `0x4000` (16 384 octets), compatible Galaxy S25 / Android 15–17.
- **Audit monochrome (`app/src/main`)** : **0** littéral couleur non-monochrome (`R == G == B` sur 100 % des ressources et thèmes).

---

## 3. Tests matériels physiques (transparence stricte)

**État constaté (`adb devices -l`)** : aucun appareil physique ni émulateur connecté en USB au poste de compilation durant le cycle DialMesh 3.0. **Aucun résultat de test matériel n'a été simulé ni inventé.**

| # | Scénario matériel cible (Samsung Galaxy S25 Android 17 ↔ Xiaomi Redmi 13C Android 15) | Statut DialMesh 3.0 |
|---|---|---|
| 1 | Installation APK 3.0 sur Galaxy S25 et Redmi 13C | Non testé (aucun appareil USB connecté) |
| 2 | Permissions Bluetooth / Micro / Notifications au premier lancement | Non testé (aucun appareil USB connecté) |
| 3 | Scan Bluetooth Classic + BLE & filtres / favoris / renommage | Non testé (aucun appareil USB connecté) |
| 4 | Connexion RFCOMM directe S25 ↔ Redmi 13C + historique persistant | Non testé (aucun appareil USB connecté) |
| 5 | Appel vocal bidirectionnel chiffré Opus E2EE + `SafetyNumber` | Non testé (aucun appareil USB connecté) |
| 6 | Changement de sortie audio (Écouteur / Haut-parleur / Casque BT / USB-C) | Non testé (aucun appareil USB connecté) |
| 7 | Reconnexion après coupure Bluetooth ou éloignement (`autoReconnectEnabled`) | Non testé (aucun appareil USB connecté) |
| 8 | Mode Relais volontaire (activation explicite + arrêt d'urgence immédiat) | Non testé (aucun appareil USB connecté) |
| 9 | Exécution des 7 auto-tests de diagnostic sur matériel réel + export rapport | Non testé (aucun appareil USB connecté) |
| 10 | Fluidité 120 Hz sur Galaxy S25 & 60 Hz sur Redmi 13C + mode Réduction d'animations | Non testé (aucun appareil USB connecté) |
