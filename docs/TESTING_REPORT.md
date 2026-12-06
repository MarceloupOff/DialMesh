# Rapport de Tests — DialMesh 3.1 (`3.1.0`, `versionCode = 5`)

## 1. Tests logiciels automatisés (exécutés et vérifiés)

Commande exécutée :
```powershell
.\gradlew.bat clean assembleDebug testDebugUnitTest --console=plain
```

**Résultat global** : **77 / 77 tests réussis** (`0` échec, `0` erreur, `0` ignoré) sur les **12 modules**.

| Module | Suite de tests | Tests | Résultat |
|---|---|---:|---|
| `:app` | `AppModuleTest` (incl. 9 auto-tests diagnostic réels) | 6 | Réussi |
| `:audio` | `AdaptiveJitterBufferTest` (6), `AudioModuleTest` (4), `SilentSoundPolicyTest` (1) | 11 | Réussi |
| `:bluetooth` | `BluetoothModuleTest` (7), `BluetoothMultiTechTest` (4) | 11 | Réussi |
| `:call` | `CallModuleTest` | 5 | Réussi |
| `:codec` | `CodecModuleTest` | 6 | Réussi |
| `:diagnostics` | `DiagnosticsModuleTest` | 5 | Réussi |
| `:messaging` | `MessagingModuleTest` (E2EE/tamper/expiration, 2-téléphones RFCOMM + coexistence voix + zéro fuite log, file hors ligne + reconnexion, relais Store-and-Forward opt-in, SQLite + migration `v1 → v2`) | 5 | Réussi |
| `:protocol` | `ProtocolModuleTest` | 6 | Réussi |
| `:relay` | `RelayModuleTest` | 4 | Réussi |
| `:routing` | `RoutingModuleTest` | 4 | Réussi |
| `:security` | `SecurityModuleTest` | 9 | Réussi |
| `:storage` | `StorageModuleTest` | 5 | Réussi |
| **Total** | **15 suites (12 modules)** | **77** | **0 échec** |

---

## 2. Vérifications APK, Permissions & Alignement 16 Ko

- **APK** : `C:\DialMesh\app\build\outputs\apk\debug\app-debug.apk`
- **Version** : `versionName='3.1.0'`, `versionCode='5'`, `minSdkVersion='31'`, `targetSdkVersion='36'`
- **Taille** : `80 942 525` octets (`77,19 Mo`)
- **SHA-256** : `25A4EA3C5CE8B3C7757EA85DB2E2F7C77D593FBE8D9CB6BD83EB6B25A13075F8`
- **Permissions (`aapt2 dump permissions`)** : **0** `INTERNET`, **0** `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`, `BLUETOOTH_SCAN` annotée `neverForLocation`.
- **Alignement ELF 16 Ko (`llvm-readelf -l`)** : tous les segments `LOAD` de `libdialmesh_opus.so` (`arm64-v8a` et `x86_64`) sont alignés sur `0x4000` (**16 Ko**).

---

## 3. Tests matériels physiques (transparence stricte)

- **Samsung Galaxy S25 (`SM-S931B`, série `RFCY317QY9X`)** : connecté en USB — installation APK 3.1.0 + lancement vérifiés (voir sortie `adb` dans le rapport final).
- **Xiaomi Redmi 13C** : **Non connecté en USB** durant cette session — les scénarios croisés **S25 ↔ Redmi 13C** (envoi/réception RFCOMM réel, accusés `Reçu`/`Lu`, persistance après redémarrage, reprise après coupure Bluetooth, coexistence appel + message, relais multi-sauts 3 téléphones) restent **Non testés physiquement** (protocole détaillé dans [MESSAGING_PROTOCOL.md](MESSAGING_PROTOCOL.md)).
