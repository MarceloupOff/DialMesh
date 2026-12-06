# Rapport de Tests — DialMesh 2.1

## 1. Tests logiciels automatisés (exécutés et vérifiés)

Commande exécutée :
```powershell
.\gradlew.bat assembleDebug testDebugUnitTest --console=plain
```

| Module | Suite de tests | Couverture vérifiée |
|---|---|---|
| `:diagnostics` | `DiagnosticsModuleTest` | Ring-buffer borné, concurrence, anonymisation (`LogSanitizer`), collecteur de métriques. |
| `:storage` | `StorageModuleTest` | Persistance DataStore Robolectric, défauts stricts (`relayModeEnabled=false`, `soundNotificationsEnabled=false`, `ThemeMode.SYSTEM`, `hapticFeedbackEnabled=true`), stores atomiques. |
| `:protocol` | `ProtocolModuleTest` | Encodage/décodage binaire, CRC32, rejet trames corrompues/surdimensionnées, framing anti-OOM, déduplication, TTL. |
| `:security` | `SecurityModuleTest` | Identité `Ed25519`, stockage chiffré, handshake `A↔B↔C`, rejet MITM/spoofing, `TOFU`/`Strict`/KeyMismatch, AEAD + AAD tamper, anti-rejeu 128 paquets, rotation de clés, rate-limiter. |
| `:codec` | `CodecModuleTest` | `OpusConfig`, `AdaptiveBitrateController` AIMD, encodage/décodage/FEC/PLC, fermeture sécurisée. |
| `:audio` | `AudioModuleTest`, `AdaptiveJitterBufferTest`, `SilentSoundPolicyTest` | `AdaptiveJitterBuffer` (réordonnancement, doublons, overflow, PLC/FEC), focus/routage audio (incl. `BLUETOOTH_LE_AUDIO`), politique sonore silencieuse par défaut (zéro son modem 56K / faux bip). |
| `:bluetooth` | `BluetoothModuleTest`, `BluetoothMultiTechTest` | RFCOMM `HELLO` + `cancelDiscovery()` + reconnexion backoff + cap matériel ; BLE ADV 8 octets non sensibles ; détection Dual Mode ; sélection intelligente `BluetoothTransportManager` ; blocage voix pour appareil BLE-only ; préservation lien RFCOMM stable ; GATT signalisation uniquement. |
| `:routing` | `RoutingModuleTest` | Préférence chemin direct 1-saut, hystérésis + confirmation, prévention boucle `A-B-C-A`, découverte 3 nœuds et failover instantané 4 nœuds. |
| `:relay` | `RelayModuleTest` | Consentement `false` par défaut, opacité E2EE bit-à-bit `A→B→C`, kill switch immédiat, dédup/TTL/rate-limit/batterie critique. |
| `:call` | `CallModuleTest` | `ForegroundServiceTypeResolver` Android 14+, **TEST A** (2 téléphones direct), **TEST B** (3 téléphones relayé), **TEST C** (perte relais B + failover D), **TEST D** (réseau instable 18% pertes + gigue). |
| `:app` | `AppModuleTest` | Manifeste fusionné sans `INTERNET` ni localisation, zéro appareil fictif, navigation sur les 7 écrans (incl. `BluetoothScreen`), persistance des réglages + export diagnostic anonymisé, découverte/connexion RFCOMM 2 nœuds, et validation stricte de la palette **AMOLED Monochrome** (`#000000`, `#0A0A0A`, `#111111`, `#242424`, `#FFFFFF`, `#A0A0A0`, `R == G == B`). |

---

## 2. Tests matériels physiques (transparence stricte)

**État actuel de l'environnement de build (`adb devices`)** : aucun téléphone physique ni émulateur n'était connecté en USB au poste de compilation durant la construction de DialMesh 2.0. **Aucun résultat de test matériel n'a été inventé.**

### À exécuter sur matériel réel après installation de `app-debug.apk` (v2.1.0) :
- **Samsung Galaxy S25 (Android 17)** : vérifier l'écran *Technologies Bluetooth* (Classic, RFCOMM, BLE, GATT Client/Server, Advertising, A2DP, HFP, LE Audio/LC3, Bluetooth Mesh = Non pris en charge), mode Sombre/Clair, retour haptique, silence par défaut.
- **Xiaomi Redmi 13C (Android 15)** : vérifier les mêmes technologies matérielles et la dégradation gracieuse si LE Audio ou Extended Advertising n'est pas supporté par le chipset.
- **Tests croisés S25 ↔ Redmi 13C** : non-régression de la connexion RFCOMM, découverte BLE Dual Mode, appel vocal bidirectionnel Opus E2EE, vérification du `SafetyNumber`, changement de périphérique audio local, reconnexion après coupure Bluetooth.
- **Tests Mesh (3 appareils)** : suivre [TESTING_THREE_PHONES.md](TESTING_THREE_PHONES.md) dès qu'un 3e téléphone est disponible.
