# Spécification du Protocole Binaire & Routage Mesh (DialMesh v1)

Ce document spécifie de manière exacte le format binaire sur le fil (*wire protocol*) du module `:protocol`, le cadrage de flux RFCOMM, les 15 types de messages, ainsi que les algorithmes de routage multi-sauts (`:routing`) et de relais (`:relay`).

---

## 1. Constantes Globales (`ProtocolConstants`)

| Constante | Valeur | Description |
| :--- | :--- | :--- |
| `PROTOCOL_VERSION` | `1` (`0x01`) | Version courante du protocole binaire DialMesh |
| `MAGIC_SHORT` | `0x444D` (`"DM"`) | Signature magique 16 bits Big-Endian de synchronisation |
| `NODE_ID_BYTES` | `16` (128 bits) | Identifiant de nœud = `SHA-256(Ed25519PublicKey)[0..15]` |
| `SESSION_ID_BYTES` | `16` (128 bits) | Identifiant aléatoire unique de session d'appel / handshake |
| `HEADER_BYTES` | `64` octets | Taille fixe de l'en-tête `PacketHeader` |
| `CRC32_BYTES` | `4` octets | Somme de contrôle IEEE 802.3 CRC-32 en fin de trame |
| `MIN_FRAME_BYTES` | `68` octets | Taille minimale d'une trame valide (`64 + 0 + 4`) |
| `MAX_PAYLOAD_BYTES` | `2048` octets | Taille maximale autorisée pour `payload` |
| `MAX_FRAME_BYTES` | `2200` octets | Plafond strict de trame vérifié avant allocation mémoire |
| `DEFAULT_TTL_HOPS` | `4` sauts | Budget de sauts par défaut (`maxHops = 4`) |
| `MAX_TTL_HOPS` | `5` sauts | TTL maximal toléré par le décodeur binaire |

Identifiants réservés (`NodeId`) :
- `NodeId.ZERO` : `16` octets à `0x00` (interdit comme origine ou destination).
- `NodeId.BROADCAST` : `16` octets à `0xFF` (utilisé uniquement en réception locale de voisinage / découverte `HELLO` ou `ROUTE_REQUEST`, interdit comme origine).

---

## 2. Cadrage sur Flux RFCOMM (`PacketStreamReader` / `PacketStreamWriter`)

Bluetooth Classic RFCOMM expose un flux d'octets continu (`InputStream` / `OutputStream`, analogue à un port série SPP) sans frontières de paquets natives. Chaque `WirePacket` encodé est précédé sur le flux d'un préfixe de cadrage de **6 octets** en **Big-Endian** :

```text
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|      Sync Magic (0x444D)      |     Frame Length (octets)     |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|  Frame Length (suite, 32b BE) |   Encoded WirePacket (68..    |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+         ..2200 octets)        +
```

- **Protection anti-OOM / DoS avant allocation** : `PacketStreamReader` lit d'abord les 6 octets de préfixe, vérifie `syncMagic == 0x444D` et `frameLength in 68..2200` **avant** d'exécuter `ByteArray(frameLength)`. Un flux corrompu ou malveillant annonçant une trame de plusieurs mégaoctets est rejeté instantanément par `ProtocolValidationException(FRAME_TOO_LARGE)` sans surconsommation RAM.
- **Écriture thread-safe** : `PacketStreamWriter` sérialise le préfixe et la trame sous verrou atomique suivi d'un `output.flush()`.

---

## 3. Structure Binaire d'un `WirePacket` (64 octets d'en-tête + Payload + CRC32)

Tous les entiers multi-octets sont encodés en **Big-Endian** (`ByteOrder.BIG_ENDIAN`).

| Offset (octets) | Taille | Champ | Type / Contrainte |
| :---: | :---: | :--- | :--- |
| `0..1` | 2 B | `magic` | `Short = 0x444D` (`"DM"`) |
| `2` | 1 B | `version` | `Byte = 0x01` |
| `3` | 1 B | `type` | Code `PacketType` (`0x01` à `0x0F`) |
| `4` | 1 B | `flags` | Masque de bits `PacketFlags` (bits inconnus `> 0x07` rejetés) |
| `5` | 1 B | `ttl` | Entier non signé `0..5` (sauts restants) |
| `6..21` | 16 B | `sessionId` | `SessionId` sur 128 bits (`SessionId.NONE` si hors session) |
| `22..37` | 16 B | `origin` | `NodeId` de l'émetteur initial (≠ `ZERO`, ≠ `BROADCAST`) |
| `38..53` | 16 B | `destination` | `NodeId` du destinataire final ou `BROADCAST` (≠ `ZERO`) |
| `54..61` | 8 B | `sequenceNumber` | `Long` monotone `>= 0` |
| `62..63` | 2 B | `payloadLength` | `UShort` `0..2048` (doit correspondre exactement à la taille du payload) |
| `64..(64+N-1)` | `N` B | `payload` | Charge utile (`0..2048` octets) |
| `64+N..(67+N)` | 4 B | `crc32` | `CRC-32` calculé sur les octets `0 .. (64 + N - 1)` |

### Drapeaux d'En-Tête (`PacketFlags`)
- `0x00` (`NONE`) : aucun drapeau.
- `0x01` (`ENCRYPTED`) : la charge utile contient une enveloppe chiffrée de bout en bout (`E2eeSessionCipher`).
- `0x02` (`ACK_REQUESTED`) : accusé applicatif souhaité.
- `0x04` (`RELAYED`) : positionné automatiquement par `HopGuard` dès qu'un paquet a traversé au moins un relais intermédiaire.

### Données Associées Authentifiées (`AAD` de 58 octets pour l'E2EE)
La méthode `PacketHeader.toAadBytes()` extrait une empreinte canonique de **58 octets** :
`version (1B) || type (1B) || sessionId (16B) || origin (16B) || destination (16B) || sequenceNumber (8B)`.
Les champs modifiés à chaque saut (`ttl`, `flags.RELAYED` et le `crc32` externe) sont **intentionnellement exclus** de l'`AAD` afin qu'un relais légitime puisse décrémenter le `ttl` sans invalider le tag d'authentification `ChaCha20-Poly1305` vérifié par le destinataire final, tout en interdisant au relais de modifier l'origine, la destination, le type ou le numéro de séquence.

---

## 4. Table des 15 Types de Paquets (`PacketType`)

| Code | Nom | Relayable (`isRelayable`) | Format de charge utile (`ControlPayloads.kt`) | Rôle |
| :---: | :--- | :---: | :--- | :--- |
| `0x01` | `HELLO` | Non (lien 1-saut) | `HelloPayload` (JSON UTF-8) | Identification mutuelle obligatoire à l'ouverture d'un socket RFCOMM (`nodeId`, `displayName`, `relayAvailable`, slots). |
| `0x02` | `HANDSHAKE` | **Oui** | `HandshakePayload` (JSON UTF-8) | Échange de clés authentifié en 3 étapes (`INIT`, `RESPONSE`, `CONFIRM`) avec clés `Ed25519`/`X25519`, nonces et signatures. |
| `0x03` | `PING` | **Oui** | `PingPayload` (JSON UTF-8) | Sonde de mesure RTT (`pingId`, `originTimestampNano`). |
| `0x04` | `PONG` | **Oui** | `PongPayload` (JSON UTF-8) | Réponse à `PING` retournant `originTimestampNano` pour calcul exact du RTT et de la gigue. |
| `0x05` | `CALL_REQUEST` | **Oui** | Chiffré E2EE (`CallRequestPayload`) | Demande d'appel entrant (`callId`, nom appelant, fréquence/débit Opus souhaités). |
| `0x06` | `CALL_ACCEPT` | **Oui** | Chiffré E2EE (`CallAcceptPayload`) | Acceptation explicite de l'appel par l'utilisateur distant et paramètres audio négociés. |
| `0x07` | `CALL_REJECT` | **Oui** | Chiffré E2EE (`CallRejectPayload`) | Refus d'appel ou occupation (`reason`). |
| `0x08` | `CALL_END` | **Oui** | Chiffré E2EE (`CallEndPayload`) | Raccrochage propre avec motif et durée d'appel. |
| `0x09` | `AUDIO` | **Oui** | Chiffré E2EE (`AudioFrameHeader` binaire) | Trame vocale Opus temps réel de 20 ms chiffrée de bout en bout. |
| `0x0A` | `ROUTE_ADVERTISEMENT` | Non (voisinage) | `RouteAdvertisementPayload` (JSON UTF-8) | Annonce périodique ou sur événement des destinations atteignables (avec *split-horizon*). |
| `0x0B` | `ROUTE_REQUEST` | **Oui** (`MeshRouter`) | `RouteRequestPayload` (JSON UTF-8) | Découverte réactive d'itinéraire multi-sauts incluant le vecteur de chemin `visitedNodes`. |
| `0x0C` | `ROUTE_RESPONSE` | **Oui** (`MeshRouter`) | `RouteResponsePayload` (JSON UTF-8) | Réponse unicast le long du chemin inverse contenant `routePath` complet et RTT estimé. |
| `0x0D` | `RELAY_STATUS` | Non (voisinage) | `RelayStatusPayload` (JSON UTF-8) | Notification d'activation ou d'arrêt immédiat du mode relais (`relayEnabled`, batterie, charge). |
| `0x0E` | `KEEPALIVE` | Non (lien 1-saut) | Vide (`0` octet) | Maintien de vie léger sur liaison RFCOMM silencieuse. |
| `0x0F` | `ERROR` | Non | `ErrorPayload` (JSON UTF-8) | Signalement d'erreur protocolaire structurée (`code`, `reason`). |

---

## 5. En-Tête Binaire Compact des Trames Audio (`AudioFrameHeader`)

Pour minimiser le surcoût radio à 50 trames/seconde, les trames vocales n'utilisent pas JSON mais un en-tête binaire fixe de **17 octets** suivi des octets Opus (le tout encapsulé dans `E2eeSessionCipher`) :

| Offset | Taille | Champ | Description |
| :---: | :---: | :--- | :--- |
| `0..7` | 8 B | `frameSeq` | Numéro de trame vocale monotone (`Long` Big-Endian `>= 0`) |
| `8..11` | 4 B | `codecRateHz` | Fréquence d'échantillonnage Opus (ex: `16000` Hz) |
| `12..15` | 4 B | `bitrateBps` | Débit cible courant de l'encodeur (ex: `20000` bps) |
| `16` | 1 B | `flags` | `0x01` (`FLAG_INBAND_FEC`) si les données LBRR FEC sont incluses |
| `17..fin` | Variable | `opusBytes` | Trame compressée Opus (~30 à 80 octets pour 20 ms) |

Une fois chiffrée par `E2eeSessionCipher`, la charge utile du `WirePacket(AUDIO)` contient :
`[keyEpoch: 4 octets BE] || [ChaCha20(17B AudioFrameHeader + opusBytes)] || [Tag Poly1305: 16 octets]`.
Pour une trame Opus typique de 50 octets à 20 kbps, la charge utile totale sur RFCOMM est donc de `4 + 17 + 50 + 16 = 87 octets` (+ 64 octets d'en-tête + 4 octets CRC32 + 6 octets de préfixe stream = **161 octets toutes les 20 ms**, soit **~64,4 kbps bruts** sur une liaison RFCOMM supportant typiquement 700 à 2 000 kbps).

---

## 6. Prévention des Boucles, Déduplication & Garde de Sauts

DialMesh combine trois barrières indépendantes empêchant toute boucle infinie ou tempête de diffusion (*broadcast storm*) :

1. **`DeduplicationCache` (`maxSize = 2048..4096`, `ttlMs = 30_000 ms`)** :
   - Table LRU thread-safe indexée par le triplet `(origin: NodeId, type: PacketType, sequenceNumber: Long)`. Tout paquet déjà observé durant les 30 dernières secondes est immédiatement ignoré.
2. **Vecteur de chemin (`HopGuard.isLoopFreePath`)** :
   - Les paquets `ROUTE_REQUEST`, `ROUTE_RESPONSE` et `ROUTE_ADVERTISEMENT` transportent la liste ordonnée des nœuds traversés (`visitedNodes` / `routePath`). Tout message contenant déjà `localNodeId`, comportant un doublon ou atteignant `maxHops = 4` est rejeté.
3. **Décrémentation stricte du TTL (`HopGuard.decrementOrDrop`) & Anti-épingle à cheveux** :
   - Avant tout transfert sur un relais, `nextTtl = packet.header.ttl - 1`. Si `nextTtl <= 0`, si `!type.isRelayable`, si `origin == localNodeId`, ou si `nextHop == fromNeighbor` (boucle en épingle à cheveux), le paquet est détruit.

---

## 7. Algorithme de Scoring Composite & Anti-Battement (`MeshRouter` & `RouteScorer`)

Pour chaque destination connue, `MeshRouter` maintient les candidats directs (1 saut) et relayés (2 à 4 sauts) et calcule un score de qualité $S \in [0, 145]$ :

$$S = S_{\text{latence}} + S_{\text{livraison}} + S_{\text{gigue}} + S_{\text{stabilité}} + S_{\text{capacité}} - P_{\text{sauts}} + B_{\text{direct}}$$

avec :
- $S_{\text{latence}} = 30 \cdot e^{-\text{RTT}_{\text{ms}} / 180}$ (0 à 30 points)
- $S_{\text{livraison}} = 35 \cdot (1 - \text{perte})^2$ (0 à 35 points, pénalisant fortement les pertes lourdes)
- $S_{\text{gigue}} = 15 \cdot e^{-\text{jitter}_{\text{ms}} / 60}$ (0 à 15 points)
- $S_{\text{stabilité}} = 12 \cdot (1 - e^{-\text{uptime}_{\text{s}} / 8})$ (0 à 12 points, favorisant les liaisons établies stables)
- $S_{\text{capacité}} = 8$ en direct, ou $8 \cdot \frac{\text{slotsLibres}}{\text{slotsMax}}$ via relais
- $P_{\text{sauts}} = 14 \cdot (\text{hops} - 1)$ (pénalité de contention radio par saut additionnel)
- **Préférence absolue pour le lien direct (`DIRECT_PATH_PREFERENCE_BONUS`)** :
  $$B_{\text{direct}} = \begin{cases} +45.0 & \text{si } \text{hops} = 1 \land \text{RTT} \le 320\text{ ms} \land \text{perte} \le 22\% \land \text{jitter} \le 120\text{ ms} \\ 0 & \text{sinon} \end{cases}$$
  Ainsi, une connexion directe RFCOMM 1-saut utilisable pour la voix l'emporte **toujours** sur un chemin relayé multi-sauts.

### Hystérésis et Fenêtre de Confirmation (Anti-Flapping)
- **Stabilité en régime continu** : tant que le `nextHop` actif reste connecté, une route candidate alternative ne remplace la route active **que** si son score dépasse celui de la route courante d'au moins **`HYSTERESIS_DELTA = 10.0` points** de façon continue pendant **`CONFIRMATION_WINDOW_MS = 3 000 ms`** sur au moins **`2` réévaluations consécutives**. Un pic isolé de RTT ne provoque donc aucun basculement intempestif.
- **Bascule rapide sans délai sur panne réelle** : à l'inverse, si le voisin `nextHop` actif se déconnecte ou émet `RELAY_STATUS(relayEnabled = false)`, `MeshRouter` invalide instantanément la route rompue et bascule **en 0 ms (sans attendre la fenêtre d'hystérésis)** sur le meilleur relais survivant disponible ou lance immédiatement un `ROUTE_REQUEST`.
