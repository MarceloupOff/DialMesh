# Architecture Technique de DialMesh

Ce document décrit l'architecture logicielle complète de **DialMesh**, son graphe acyclique dirigé (DAG) de 11 modules Gradle, le pipeline vocal temps réel chiffré de bout en bout sur Bluetooth Classic RFCOMM, la gestion du service de premier plan Android 12–16 (dont Samsung Galaxy S25), ainsi que les mécanismes de protection des ressources et de la batterie.

---

## 1. Principes Directeurs d'Ingénierie

1. **Autonomie radio stricte (100 % Bluetooth multi-technologies)** :
   - Aucune permission `android.permission.INTERNET`, aucun socket TCP/UDP, aucun Wi-Fi Direct, aucun serveur relais distant, aucune carte SIM requise.
   - Transport vocal & Mesh principal : sockets **Bluetooth Classic RFCOMM** authentifiés et chiffrés (`"DialMeshRFCOMM"`, UUID `8f54d1a1-6e58-4b92-9c56-5600d1a1be58`).
   - Découverte & signalisation basse consommation : **BLE Advertising** (8 octets non sensibles) + **BLE GATT Client/Server** (service `8f54d1a2-6e58-4b92-9c56-5600d1a1be58`) coordonnés par `BluetoothTransportManager`.
2. **Séparation stricte des responsabilités et absence totale de cycles** :
   - L'application est découpée en **11 modules Android/Kotlin** répartis en **7 couches topologiques strictes (`L0` → `L6`)**.
   - Toute dépendance pointe exclusivement vers une couche inférieure (`couche(dépendance) < couche(module)`), rendant mathématiquement impossible toute dépendance circulaire.
3. **Zéro simulation mensongère en production** :
   - Le binaire Android utilise exclusivement `AndroidRfcommTransport`, `OpusVoiceCodec` (`libopus 1.5.2` natif JNI), `AudioCaptureEngine` (`AudioRecord`), `AudioPlaybackEngine` (`AudioTrack`) et `AndroidKeyStoreMasterKeyWrapper`.
   - Les doublures déterministes (`SimulatedRfcommNetwork`, `DeterministicAdpcmCodec`, `SoftwareMasterKeyWrapper`, `InMemorySettingsRepository`) sont isolées derrière des interfaces propres afin de permettre des tests multi-téléphones reproductibles sur JVM hôte sans jamais polluer l'exécution réelle.
4. **Compatibilité native Android 15 / 16 & Samsung Galaxy S25 (pages mémoire 16 Ko)** :
   - La bibliothèque native `libdialmesh_opus.so` (`arm64-v8a` et `x86_64`) est compilée avec NDK `28.2.13676358` (r28c LTS), `-Wl,-z,max-page-size=16384` et `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`. Tous ses segments ELF `LOAD` sont alignés sur `0x4000` (16 Ko).

---

## 2. Graphe Acyclique des 11 Modules (`L0` → `L6`)

```mermaid
flowchart TD
    L6[":app (L6)<br/>Interface Jetpack Compose Material 3 / One UI & DI"]
    L5[":call (L5)<br/>Orchestration d'appel & DialMeshForegroundService"]
    L4[":relay (L4)<br/>Relais consenti, filtrage TTL/dédup & quota"]
    L3[":routing (L3)<br/>Routage multi-sauts, score composite & hystérésis"]
    L2_SEC[":security (L2)<br/>Ed25519, X25519, ChaCha20-Poly1305, Anti-replay"]
    L2_BT[":bluetooth (L2)<br/>RFCOMM, BLE Adv/GATT, HardwareInspector & TransportManager"]
    L1_STO[":storage (L1)<br/>DataStore, Pairs de confiance & KeyBlobStore"]
    L1_PRO[":protocol (L1)<br/>Trames binaires v1, CRC32, Payloads & HopGuard"]
    L1_COD[":codec (L1)<br/>JNI C++ Xiph libopus 1.5.2 & Débit adaptatif"]
    L1_AUD[":audio (L1)<br/>AudioRecord AEC/NS, JitterBuffer, AudioTrack & SilentPolicy"]
    L0[":diagnostics (L0)<br/>Journal circulaire sanitisé & télémétrie temps réel"]

    L6 --> L5
    L5 --> L4
    L5 --> L3
    L5 --> L2_BT
    L5 --> L2_SEC
    L5 --> L1_COD
    L5 --> L1_AUD
    L5 --> L1_PRO
    L5 --> L1_STO
    L5 --> L0

    L4 --> L3
    L4 --> L2_BT
    L4 --> L2_SEC
    L4 --> L1_PRO
    L4 --> L1_STO
    L4 --> L0

    L3 --> L2_BT
    L3 --> L1_PRO
    L3 --> L0

    L2_SEC --> L1_PRO
    L2_SEC --> L1_STO
    L2_SEC --> L0

    L2_BT --> L1_PRO
    L2_BT --> L0

    L1_STO --> L0
    L1_PRO --> L0
    L1_COD --> L0
    L1_AUD --> L0
```

### Tableau Récapitulatif des Modules et Responsabilités

| Couche | Module | Package Kotlin | Dépendances internes | Responsabilité principale |
| :---: | :--- | :--- | :--- | :--- |
| **L0** | `:diagnostics` | `com.dialmesh.diagnostics` | *(aucune)* | `DialMeshLogger`, `InMemoryLogger` (tampon circulaire borné à 500 entrées), `LogSanitizer` (masquage automatique des clés et échantillons audio), `DiagnosticsCollector` (`StateFlow<DiagnosticsSnapshot>`). |
| **L1** | `:storage` | `com.dialmesh.storage` | `:diagnostics` | `SettingsRepository` (`DataStore` AndroidX), `DialMeshSettings` (`relayModeEnabled = false` par défaut), `TrustedPeerStore` (empreintes TOFU / vérifiées), `KeyBlobStore` (écriture atomique et effacement sécurisé). |
| **L1** | `:protocol` | `com.dialmesh.protocol` | `:diagnostics` | Format binaire versionné (`MAGIC 0x444D`, en-tête fixe 64 octets + charge utile ≤ 2048 octets + `CRC32` 4 octets), `PacketStreamReader`/`Writer`, 15 `PacketType`, `AudioFrameHeader` (17 octets), `DeduplicationCache`, `HopGuard`. |
| **L1** | `:codec` | `com.dialmesh.codec` | `:diagnostics` | Pont JNI C++ (`opus_jni.cpp`) autour de Xiph `libopus 1.5.2` (`OPUS_APPLICATION_VOIP`, FEC intra-bande, PLC), `OpusConfig` (16 kHz mono, trames de 20 ms = 320 échantillons), `AdaptiveBitrateController` (10 à 32 kbps avec hystérésis AIMD). |
| **L1** | `:audio` | `com.dialmesh.audio` | `:diagnostics` | `AudioCaptureEngine` (`VOICE_COMMUNICATION`, `AcousticEchoCanceler`, `NoiseSuppressor`, `AutomaticGainControl`), `AdaptiveJitterBuffer` (RFC 3550 EWMA, profondeur cible 40–160 ms, plafond 500 ms), `AudioPlaybackEngine` (`PERFORMANCE_MODE_LOW_LATENCY`), `AudioSessionManager` (API 31+ `setCommunicationDevice`), `Modem56kSynthesizer` & `ModemSoundPlayer` (synthèse mathématique PCM 16 bits locale). |
| **L2** | `:security` | `com.dialmesh.security` | `:diagnostics`, `:protocol`, `:storage` | Identité `Ed25519` (`NodeId = SHA-256(pub)[0..15]`), protection au repos via `AndroidKeyStore` (`AES-256-GCM`), handshake mutuellement authentifié `X25519` en 3 messages, `SafetyNumber` symétrique à 60 chiffres, chiffrement de bout en bout `ChaCha20-Poly1305` (AAD de 58 octets), `ReplayWindow` (128 paquets), rotation de clés `HKDF-SHA256` (30 000 trames), `HandshakeRateLimiter`. |
| **L2** | `:bluetooth` | `com.dialmesh.bluetooth` | `:diagnostics`, `:protocol` | `BluetoothPermissionChecker` (API 31+ sans localisation), `AndroidRfcommTransport`, `BluetoothConnectionManager` (`cancelDiscovery()` systématique avant `connect()`, validation obligatoire par échange `HELLO`, plafond adaptatif de liaisons simultanées, `PING`/`PONG`/`KEEPALIVE`, reconnexion à backoff exponentiel). |
| **L3** | `:routing` | `com.dialmesh.routing` | `:diagnostics`, `:protocol`, `:bluetooth` | `MeshRouter`, `NeighborLinkTracker`, `RouteScorer` : table de routage directe et multi-sauts (`maxHops = 4`), prévention stricte des boucles (`visitedNodes`, TTL, numéros de séquence), préférence absolue pour la voie directe 1-saut utilisable, fenêtre de confirmation de 3 s et hystérésis anti-battement, bascule immédiate sur perte d'un relais. |
| **L4** | `:relay` | `com.dialmesh.relay` | `:diagnostics`, `:storage`, `:protocol`, `:security`, `:bluetooth`, `:routing` | `RelayEngine`, `RelayPeerRateLimiter`, `AndroidRelayBatteryMonitor` : transfert opaque des paquets chiffrés uniquement sous consentement explicite (`relayModeEnabled == true`), vérification batterie (`> 15 %` ou en charge), liste blanche de types, décrémentation TTL, limitation de débit par pair (seau à jetons) et bouton d'arrêt d'urgence immédiat `stopRelayImmediately()`. |
| **L5** | `:call` | `com.dialmesh.call` | `:diagnostics` .. `:relay` | Machine à états complète d'appel (`IDLE`, `CONNECTING_RFCOMM`, `NEGOTIATING_E2EE_HANDSHAKE`, `DIALING_OUTGOING`, `INCOMING_RINGING`, `ACTIVE_CALL`, `RECONNECTING`, `ENDING`, `ENDED`), synchronisation des sons 56K sur les événements réels, `DialMeshForegroundService` et notifications d'action (`Raccrocher`, `Arrêter le relais`). |
| **L6** | `:app` | `com.dialmesh.app` | Tous (`L0`..`L5`) | Application Android Jetpack Compose au style terminal matériel 56K (1995–2002), conteneur d'injection `DialMeshContainer` et les 6 écrans fonctionnels : **Accueil**, **Appareils**, **Appel**, **Relais**, **Diagnostic**, **Paramètres**. |

---

## 3. Preuve d'Absence de Dépendances Circulaires

Soit $L(m) \in \{0, 1, 2, 3, 4, 5, 6\}$ le rang topologique attribué à chaque module $m$ dans le tableau ci-dessus :
- $L(\text{:diagnostics}) = 0$
- $L(\text{:storage}) = L(\text{:protocol}) = L(\text{:codec}) = L(\text{:audio}) = 1$
- $L(\text{:security}) = L(\text{:bluetooth}) = 2$
- $L(\text{:routing}) = 3$
- $L(\text{:relay}) = 4$
- $L(\text{:call}) = 5$
- $L(\text{:app}) = 6$

Dans tous les fichiers `build.gradle.kts`, chaque directive `implementation(project(":dep"))` vérifie strictement $L(\text{dep}) < L(m)$. Comme l'ordre strict $<$ sur $\{0..6\}$ est irreflexif et transitif, le graphe de dépendances ne peut contenir aucun cycle.

---

## 4. Pipeline Vocal Temps Réel Chiffré de Bout en Bout

Le microphone n'est ouvert **que** lorsqu'un appel entre effectivement dans l'état `ACTIVE_CALL` (après acceptation explicite par l'utilisateur appelé et validation cryptographique mutuelle). Un téléphone agissant comme **Relais B** n'active jamais `AudioCaptureEngine`, `AudioPlaybackEngine`, `OpusVoiceCodec` ni `E2eeSessionCipher`.

```mermaid
sequenceDiagram
    participant A as Téléphone A (Appelant)
    participant B as Téléphone B (Relais consenti)
    participant C as Téléphone C (Appelé)

    Note over A,C: 1. Établissement RFCOMM & Routage (HELLO + ROUTE_ADVERTISEMENT)
    A->>B: RFCOMM connect() + HELLO (NodeId A)
    B->>C: RFCOMM connect() + HELLO (NodeId B, relayAvailable=true)
    B-->>A: ROUTE_ADVERTISEMENT (C joignable via B, 2 sauts)

    Note over A,C: 2. Handshake E2EE Mutuellement Authentifié (Opaque pour B)
    A->>B: HANDSHAKE_INIT (TTL=4, Éphémère X25519 + Sig Ed25519)
    B->>C: HANDSHAKE_INIT (TTL=3, flag RELAYED)
    C->>B: HANDSHAKE_RESPONSE (TTL=4, Éphémère X25519 + Sig Ed25519)
    B->>A: HANDSHAKE_RESPONSE (TTL=3, flag RELAYED)
    A->>B: HANDSHAKE_CONFIRM (TTL=4)
    B->>C: HANDSHAKE_CONFIRM (TTL=3, flag RELAYED)

    Note over A,C: 3. Signalisation d'Appel Chiffrée & Son Modem 56K Synchronisé
    A->>C: CALL_REQUEST chiffré ChaCha20-Poly1305 (via B)
    Note right of C: Sonnerie entrante (jamais de décrochage auto)
    C->>A: CALL_ACCEPT chiffré ChaCha20-Poly1305 (via B)
    Note left of A: Tonalité SYNC_CONFIRM jouée UNIQUEMENT ici

    Note over A,C: 4. Flux Audio Bidirectionnel Temps Réel (Trames 20 ms)
    A->>B: WirePacket(AUDIO, TTL=4, Epoch + ChaCha20-Poly1305[AudioFrameHeader + Opus])
    Note over B: Vérifie consentement, CRC32, Dédup, Quota,<br/>décrémente TTL=3, aucun déchiffrement !
    B->>C: WirePacket(AUDIO, TTL=3, payload chiffré bit-à-bit identique)
```

### Chaîne Détaillée d'Émission (`TX` — toutes les 20 ms)
1. **Capture micro (`AudioCaptureEngine`)** : `AudioRecord` (`VOICE_COMMUNICATION`, 16 kHz mono, `PCM_16BIT`) sur un thread dédié `THREAD_PRIORITY_URGENT_AUDIO`, lisant exactement `320` échantillons (`640` octets) toutes les 20 ms. Attache `AcousticEchoCanceler` (AEC), `NoiseSuppressor` (NS) et `AutomaticGainControl` (AGC) matériels s'ils sont disponibles sur le `audioSessionId`.
2. **Mesure VU-mètre (`AudioLevelMeter`)** : calcul sans allocation mémoire du niveau RMS/dBFS en direct (aucun historique audio conservé). Si le micro est coupé (`mute`), le tampon PCM est mis à zéro avant encodage.
3. **Compression vocale (`OpusVoiceCodec`)** : appel JNI vers `libopus 1.5.2` (`OPUS_APPLICATION_VOIP`, `OPUS_SIGNAL_VOICE`, VBR activé, FEC intra-bande `OPUS_SET_INBAND_FEC(1)`, complexité `6`). Produit ~30 à 80 octets Opus par trame de 20 ms (selon le profil 12 / 20 / 32 kbps piloté par `AdaptiveBitrateController`).
4. **En-tête vocal compact (`AudioFrameHeader`)** : préfixe binaire de 17 octets (`frameSeq: 8B`, `codecRateHz: 4B`, `bitrateBps: 4B`, `flags: 1B`).
5. **Chiffrement E2EE (`E2eeSessionCipher`)** : chiffrement `ChaCha20-Poly1305` (clé 256 bits dérivée par `HKDF-SHA256`, nonce déterministe 96 bits `(epoch: 32b, seq: 64b)`) avec `AAD` canonique de **58 octets** liant `(version, type, sessionId, origin, destination, sequenceNumber)`.
6. **Routage & Transport (`MeshRouter` → `BluetoothConnectionManager`)** : sélection du `nextHop` optimal et écriture atomique sur le flux RFCOMM via `PacketStreamWriter`.

### Chaîne Détaillée de Réception (`RX`)
1. **Lecture trame (`PacketStreamReader`)** : vérifie le préfixe `0x444D` et la taille bornée (`68..2200` octets) **avant** toute allocation mémoire, puis valide l'intégrité `CRC32` dans `PacketCodec.decode`.
2. **Anti-rejeu & Déchiffrement (`ReplayWindow` + `E2eeSessionCipher`)** : pré-filtre la séquence sur la fenêtre glissante de 128 paquets, vérifie le tag Poly1305 sur le payload et les 58 octets d'`AAD`, puis valide définitivement la séquence dans `ReplayWindow` uniquement après authentification réussie.
3. **Tampon de gigue adaptatif (`AdaptiveJitterBuffer`)** : réordonne les paquets, élimine les doublons, estime la gigue selon la RFC 3550 et adapte dynamiquement la profondeur cible entre **2 trames (40 ms)** et **8 trames (160 ms)** (avec plafond strict à 25 trames = 500 ms évitant toute dérive de latence).
4. **Décodage Opus avec dissimulation de pertes (`FEC` / `PLC`)** :
   - Trame présente (`JitterPopResult.Frame`) → décodage normal `opus_decode`.
   - Trame manquante mais trame $N+1$ déjà reçue (`NextFrameForFec`) → reconstruction FEC intra-bande `opus_decode(..., decode_fec = 1)`.
   - Trame manquante sans suivante disponible (`MissingFrameForPlc`) → synthèse de continuité vocale `opus_decode(nullptr, 0, ...)`.
5. **Restitution basse latence (`AudioPlaybackEngine`)** : `AudioTrack` en `USAGE_VOICE_COMMUNICATION` + `PERFORMANCE_MODE_LOW_LATENCY`, routé vers l'écouteur interne, le haut-parleur ou un casque filaire/USB via `AudioManager.setCommunicationDevice` (API 31+).

---

## 5. Cycle de Vie du Service de Premier Plan (Android 12 à 16)

Android 14, 15 et 16 (notamment One UI sur Samsung Galaxy S25) imposent des règles strictes sur les types de `ForegroundService` (`foregroundServiceType="microphone|connectedDevice"`) :

- **Mode Veille Bluetooth / Mode Relais seul (aucun appel vocal actif)** :
  - `DialMeshForegroundService` démarre avec **`ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` uniquement**.
  - La permission `RECORD_AUDIO` et le type `FOREGROUND_SERVICE_TYPE_MICROPHONE` ne sont **jamais** sollicités pour faire office de relais, garantissant au niveau du système d'exploitation qu'un relais ne peut pas capturer le microphone.
- **Mode Appel Vocal Actif** :
  - Dès que l'utilisateur initie ou accepte un appel (et que `RECORD_AUDIO` est accordée), le service promeut dynamiquement son type vers `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or FOREGROUND_SERVICE_TYPE_MICROPHONE`.
  - La notification persistante affiche l'état exact (*« Appel chiffré actif »* ou *« Relais Bluetooth actif »*) et expose deux boutons `PendingIntent` immédiats : **Raccrocher** (`ACTION_HANG_UP`) et **Arrêter le relais** (`ACTION_STOP_RELAY`).
- **Extinction propre** :
  - À la fin de l'appel, le type microphone est immédiatement relâché, `AudioRecord`/`AudioTrack`/`VoiceCodec` sont fermés, les clés éphémères de session sont mises à zéro (`zeroize`), et si le mode relais est désactivé, le service s'arrête complètement.

---

## 6. Gestion de la Batterie et Protection contre l'Épuisement des Ressources

- **Découverte Bluetooth bornée** : `BluetoothConnectionManager.startBoundedDiscovery()` arrête automatiquement le scan classique au bout de `12 secondes` et appelle systématiquement `cancelDiscovery()` avant tout `socket.connect()`.
- **Plafond matériel adaptatif de piconet** : limité par défaut à `4` connexions RFCOMM simultanées ; si le contrôleur Bluetooth renvoie une erreur de saturation de slots, `canAcceptMoreConnections` passe immédiatement à `false` et le nœud cesse de s'annoncer comme relais disponible.
- **Coupe-circuit batterie du relais (`RelayBatteryMonitor`)** : si la batterie descend à **≤ 15 %** hors charge secteur, `RelayEngine` suspend automatiquement l'annonce et le transfert de relais (`pausedForLowBattery = true`) et prévient ses voisins via `RELAY_STATUS(relayEnabled = false)`.
- **Limitation de débit par pair (`RelayPeerRateLimiter` & `HandshakeRateLimiter`)** :
  - Chaque voisin est soumis à un seau à jetons (`16 Ko/s` soutenus, `85 paquets/s`) empêchant toute tempête de paquets d'épuiser le CPU ou la radio Bluetooth.
  - Les handshakes entrants sont limités à `16` sessions semi-ouvertes globales, `500 ms` de cooldown par pair et expiration automatique après `15 s`.
