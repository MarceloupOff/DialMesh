# DialMesh — Téléphonie Vocale Chiffrée Autonome sur Bluetooth Classic RFCOMM (Édition 56K)

**DialMesh** est une application native Android moderne (**Kotlin + Jetpack Compose + C/C++ JNI Opus**) permettant à deux téléphones de passer de véritables appels vocaux bidirectionnels chiffrés de bout en bout **uniquement via Bluetooth Classic RFCOMM**, directement ou à travers un **réseau maillé multi-sauts de téléphones relais consentis**, avec une identité visuelle et sonore inspirée des terminaux et modems **56K des années 1995–2002**.

- **Zéro Internet** (`aucune permission INTERNET` dans le Manifeste)
- **Zéro Wi-Fi / Zéro Wi-Fi Direct / Zéro serveur distant / Zéro carte SIM**
- **100 % Bluetooth Classic RFCOMM** (`UUID 8f54d1a1-6e58-4b92-9c56-5600d1a1be58`)
- **Compatible Android 12 à Android 16 (`minSdk = 31`, `targetSdk = 36`)**, incluant l'**alignement natif ELF 16 Ko (`0x4000`)** requis sur **Samsung Galaxy S25**

---

## Fonctionnalités Clés

1. **Appels vocaux temps réel basse latence (`Opus 1.5.2` JNI + Audio Android API 31+)** :
   - Capture `AudioRecord` (`VOICE_COMMUNICATION`, 16 kHz mono, trames de 20 ms) avec annulation d'écho (`AEC`), réduction de bruit (`NS`) et contrôle de gain (`AGC`) matériels.
   - Code source officiel **Xiph `libopus 1.5.2`** compilé nativement via Android NDK r28c (`arm64-v8a` et `x86_64`, aligné 16 Ko) avec correction d'erreurs anticipée intra-bande (**FEC**), dissimulation de pertes (**PLC**) et **contrôleur de débit adaptatif** (`10` à `32 kbps`).
   - Tampon de gigue adaptatif (`AdaptiveJitterBuffer`, RFC 3550) et restitution `AudioTrack` basse latence (écouteur, haut-parleur, casque filaire/USB).
2. **Sécurité & Chiffrement de Bout en Bout (E2EE) à Travers les Relais** :
   - Identité cryptographique locale **`Ed25519`** (`NodeId 128 bits = SHA-256(pub)[0..15]`) protégée au repos par **`AndroidKeyStore` (`AES-256-GCM`)**.
   - Accord de clés éphémère mutuellement authentifié **`X25519`** en 3 messages + dérivation directionnelle **`HKDF-SHA256`** + chiffrement **`ChaCha20-Poly1305`** avec **58 octets d'`AAD`** liant l'origine, la destination, la session et la séquence.
   - Code de sécurité symétrique vérifiable à **60 chiffres (`SafetyNumber`)**, politiques **TOFU** (avec détection stricte de changement de clé) et **Strict (pairs vérifiés uniquement)**, fenêtre anti-rejeu de **128 paquets** et rotation automatique des clés toutes les **30 000 trames**.
3. **Routage Multi-Sauts Intelligent & Relais Automatique Consenti** :
   - `MeshRouter` : découverte et maintien de routes directes et relayées (jusqu'à 4 sauts), prévention stricte des boucles (`visitedNodes`, `TTL`, `DeduplicationCache`), **préférence absolue pour le lien direct 1-saut utilisable**, hystérésis + fenêtre de confirmation de `3 s` anti-battement, et bascule instantanée en cas de chute d'un relais.
   - `RelayEngine` : **strictement désactivé par défaut (`relayModeEnabled = false`)**. Lorsqu'un utilisateur y consent explicitement, le relais transfère de manière 100 % opaque les trames chiffrées **sans jamais sonner, sans jamais ouvrir son microphone et sans pouvoir déchiffrer la voix**, avec protection batterie (`≤ 15 %`), limitation de débit par pair et bouton d'**arrêt immédiat d'urgence**.
4. **Identité Rétro Modem 56K Authentique & Utile** :
   - Synthétiseur audio PCM 16 bits mathématique 100 % original (`Modem56kSynthesizer`, zéro fichier audio externe) dont les 5 phases (`OFF_HOOK_DIAL_TONE`, `HANDSHAKE_ANSAM`, `TRAINING_SCRAMBLER`, `SYNC_CONFIRM`, `CONNECTION_FAILED`) sont **strictement synchronisées sur l'état réel de la liaison** (jamais d'accord de confirmation tant que le handshake E2EE et l'acceptation d'appel ne sont pas confirmés).
   - Interface Jetpack Compose à 6 écrans complets : **Accueil**, **Appareils**, **Appel**, **Relais**, **Diagnostic**, **Paramètres**.

---

## Architecture Multi-Modules (11 Modules sans Dépendances Circulaires)

| Couche | Module | Description |
| :---: | :--- | :--- |
| **L0** | `:diagnostics` | Journal circulaire borné sanitisé (`LogSanitizer`) et collecteur de métriques temps réel. |
| **L1** | `:storage` | Préférences `DataStore` (`SettingsRepository`), magasin de pairs de confiance (`TrustedPeerStore`) et stockage atomique de blobs (`KeyBlobStore`). |
| **L1** | `:protocol` | Protocole binaire v1 (`MAGIC 0x444D`, en-tête 64 octets, `CRC32`), cadrage de flux RFCOMM, 15 `PacketType`, `AudioFrameHeader` (17 octets), `DeduplicationCache`, `HopGuard`. |
| **L1** | `:codec` | Pont JNI C++ sur Xiph `libopus 1.5.2` (aligné 16 Ko) et `AdaptiveBitrateController`. |
| **L1** | `:audio` | Capture `AudioRecord` (AEC/NS/AGC), `AdaptiveJitterBuffer`, lecture `AudioTrack`, routage audio API 31+ et synthétiseur PCM 56K. |
| **L2** | `:security` | `Ed25519`, `X25519`, `HKDF-SHA256`, `ChaCha20-Poly1305`, `AndroidKeyStore`, `SafetyNumber`, `ReplayWindow` (128 paquets) et `HandshakeRateLimiter`. |
| **L2** | `:bluetooth` | Transport Bluetooth Classic RFCOMM (`AndroidRfcommTransport`), permissions API 31+ sans GPS, `BluetoothConnectionManager` (`HELLO` obligatoire, `PING`/`PONG`, reconnexion backoff) et simulateur de topologie pour tests JVM (`SimulatedRfcommNetwork`). |
| **L3** | `:routing` | `MeshRouter` & `RouteScorer` : routage multi-sauts sans boucle, préférence directe, hystérésis et bascule rapide. |
| **L4** | `:relay` | `RelayEngine` : relais consenti opaque E2EE, garde batterie, seau à jetons par pair et arrêt immédiat. |
| **L5** | `:call` | `CallController` (machine à états complète d'appel + pipeline vocal chiffré) et `DialMeshForegroundService` (`connectedDevice` / `microphone`). |
| **L6** | `:app` | Interface Android Jetpack Compose (6 écrans rétro 56K) et conteneur d'injection `DialMeshContainer`. |

---

## Pile Technique & Versions Documentées (`gradle/libs.versions.toml`)

- **JDK** : `21.0.13` (cible bytecode JVM `17`)
- **Gradle / AGP / Kotlin** : Gradle `9.1.0` • Android Gradle Plugin `9.0.1` • Kotlin `2.3.20`
- **SDK / NDK Android** : `minSdk = 31` (Android 12) • `compileSdk = 36` • `targetSdk = 36` • Build-Tools `36.0.0` • NDK `28.2.13676358` (r28c LTS) • CMake `3.22.1`
- **Bibliothèques Kotlin & AndroidX** : Coroutines `1.10.2` • Kotlinx Serialization JSON `1.10.0` • Compose BOM `2026.03.01` • Core KTX `1.18.0` • Activity Compose `1.13.0` • Lifecycle `2.10.0` • Navigation Compose `2.9.8` • DataStore Preferences `1.2.1`
- **Cryptographie & Audio** : Google Tink Android `1.20.0` • BouncyCastle `bcprov-jdk18on:1.80` + JCA Android/`AndroidKeyStore` • Xiph `libopus 1.5.2` officiel compilé depuis les sources C
- **Tests** : JUnit `4.13.2` • Kotlin Test `2.3.20` • Coroutines Test `1.10.2` • Robolectric `4.16.1` • AndroidX Test `1.7.0`

---

## Démarrage Rapide : Compilation & Installation

```powershell
# 1. Compiler l'APK Debug complet
.\gradlew.bat assembleDebug

# 2. Exécuter toutes les suites de tests automatisés
.\gradlew.bat testDebugUnitTest

# 3. Installer sur un Samsung Galaxy S25 (après désactivation temporaire du "Bloqueur automatique" One UI et activation du Débogage USB)
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

APK généré : `app/build/outputs/apk/debug/app-debug.apk`

---

## Documentation Technique Détaillée

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Graphe des 11 modules (`L0`–`L6`), preuve d'absence de cycles, pipeline vocal temps réel et gestion `ForegroundService` Android 12–16.
- [`docs/PROTOCOL.md`](docs/PROTOCOL.md) — Spécification binaire au niveau de l'octet (`WirePacket` 64B + CRC32), cadrage de flux RFCOMM, 15 types de messages et formules de scoring/hystérésis du routage.
- [`docs/SECURITY.md`](docs/SECURITY.md) — Modèle de menaces, identité `Ed25519`/`AndroidKeyStore`, handshake `X25519` en 3 messages, `SafetyNumber` à 60 chiffres, E2EE `ChaCha20-Poly1305` multi-sauts, anti-rejeu et rotation de clés.
- [`docs/BUILD_AND_INSTALL.md`](docs/BUILD_AND_INSTALL.md) — Prérequis exacts, compilation, vérification de l'alignement mémoire 16 Ko (`llvm-readelf`) et installation pas-à-pas sur **Samsung Galaxy S25**.
- [`docs/TESTING_TWO_PHONES.md`](docs/TESTING_TWO_PHONES.md) — Protocole d'essai physique **TEST A** (appel direct chiffré entre 2 téléphones hors ligne).
- [`docs/TESTING_THREE_PHONES.md`](docs/TESTING_THREE_PHONES.md) — Protocoles d'essais physiques **TEST B** (relais `A ↔ B ↔ C`), **TEST C** (chute/arrêt du relais B & bascule) et **TEST D** (liaison radio instable).
- [`docs/KNOWN_LIMITATIONS.md`](docs/KNOWN_LIMITATIONS.md) — Limites réelles de portée Bluetooth Classic (~10–30 m/saut), plafonds de piconet RFCOMM, latence multi-sauts et contraintes batterie OEM.

---

## État de Vérification (Transparence Ingénierie)

- **Vérifications automatisées exécutées sur la machine de build** :
  - Compilation complète de tous les modules et génération de `app-debug.apk` ;
  - Vérification binaire `llvm-readelf -l` confirmant l'alignement `0x4000` (16 Ko) de `libdialmesh_opus.so` (`arm64-v8a` et `x86_64`) pour Android 15/16 et Galaxy S25 ;
  - Tests unitaires et d'intégration multi-nœuds automatisés couvrant `:diagnostics`, `:storage`, `:protocol`, `:security`, `:codec`, `:audio`, `:bluetooth`, `:routing`, `:relay`, `:call` et `:app` (incluant topologies simulées à 2, 3 et 4 nœuds, pertes de paquets, bascule de relais et opacité cryptographique bit-à-bit).
- **Tests physiques multi-appareils à exécuter sur smartphones réels** :
  - Aucun smartphone physique n'étant connecté par USB à l'environnement de compilation (`adb devices` vide), les essais acoustiques et radio réels sur 2 et 3 Samsung Galaxy S25 doivent être conduits sur le terrain en suivant [`docs/TESTING_TWO_PHONES.md`](docs/TESTING_TWO_PHONES.md) et [`docs/TESTING_THREE_PHONES.md`](docs/TESTING_THREE_PHONES.md).
