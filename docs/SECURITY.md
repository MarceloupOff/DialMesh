# Architecture de Sécurité & Modèle de Menaces (DialMesh)

DialMesh garantit l'authenticité mutuelle des correspondants et le chiffrement de bout en bout (*End-to-End Encryption*, E2EE) de la voix comme de la signalisation d'appel, y compris lorsque les paquets transitent par un ou plusieurs téléphones relais tiers non fiables.

**Règle absolue** : DialMesh n'utilise **aucun algorithme cryptographique maison**. Toutes les constructions reposent exclusivement sur des standards publiés et éprouvés (`RFC 8032 Ed25519`, `RFC 7748 X25519`, `RFC 5869 HKDF-SHA256`, `RFC 8439 ChaCha20-Poly1305`, `NIST AES-256-GCM`, `FIPS 180-4 SHA-256`).

---

## 1. Modèle de Menaces (*Threat Model*)

| Acteur / Menace | Capacités supposées | Contre-mesure implémentée dans `:security` & `:relay` |
| :--- | :--- | :--- |
| **1. Téléphone Relais curieux ou compromis (Téléphone B dans `A ↔ B ↔ C`)** | Observe tous les paquets `WirePacket` relayés, peut tenter d'écouter l'audio, de modifier les octets chiffrés, d'altérer `origin`/`destination`/`seq` ou de rejouer d'anciennes trames. | **Opacité E2EE totale** : clés de session dérivées uniquement entre A et C (`X25519`). Le relais B ne possède aucune clé de session. L'`AAD` de 58 octets lie l'en-tête au tag `Poly1305` : toute modification d'octet ou d'identité échoue immédiatement à la vérification AEAD sur C. |
| **2. Attaquant par usurpation d'identité / Sybil / MITM Bluetooth** | Présente un `NodeId` arbitraire dans `HELLO` ou remplace les clés publiques `X25519` pendant le handshake pour intercepter l'appel. | Liaison cryptographique stricte **`NodeId == SHA-256(Ed25519Pub)[0..15]`** vérifiée en temps constant + signatures `Ed25519` sur le haché complet du transcript + `SafetyNumber` symétrique à 60 chiffres + détection `UntrustedKeyChange` (`KeyMismatch`) dès qu'un pair connu change de clé. |
| **3. Attaquant par rejeu (*Replay Attack*)** | Réinjecte des paquets `CALL_REQUEST` ou des trames vocales `AUDIO` capturées précédemment pour rejouer des paroles ou désynchroniser la session. | Nonces uniques de session (2 × 32 octets) lors du handshake + fenêtre glissante anti-rejeu **`ReplayWindow` de 128 paquets** (`lowMask`/`highMask`) qui n'avance **qu'après** validation réussie du tag AEAD. |
| **4. Inondation DoS (CPU / RAM / Radio)** | Bombarde un nœud de `HANDSHAKE_INIT` factices, de trames surdimensionnées ou d'inondations de paquets à relayer. | Pré-validation de taille avant allocation (`MAX_FRAME_BYTES = 2200`), vérification de signature `Ed25519` avant pénalisation d'un pair légitime, `HandshakeRateLimiter` (plafond de 16 sessions pendantes, cooldown 500 ms/pair, max 12/min/pair) et `RelayPeerRateLimiter` (seau à jetons 16 Ko/s). |
| **5. Accès non consenti au téléphone du propriétaire du relais** | Un pair tente d'utiliser un téléphone voisin comme relais à l'insu de son propriétaire ou d'activer son micro/décrocher un appel. | `relayModeEnabled` vaut **`false` par défaut** ; aucun transfert n'a lieu sans activation explicite par l'utilisateur ; un relais n'ouvre jamais le micro et aucun appel entrant n'est jamais décroché automatiquement. |
| **6. Fuite de secrets au repos ou dans les journaux techniques** | Lecture de fichiers applicatifs ou export d'un rapport de diagnostic par l'utilisateur. | Clés privées chiffrées au repos par une clé maîtresse matérielle non exportable `AES-256-GCM` dans **`AndroidKeyStore`** ; `LogSanitizer` masque systématiquement toute clé, bloc PEM/Base64/Hex ≥ 64 car. et tableau d'échantillons PCM/Opus. |

---

## 2. Identité Cryptographique Locale & Stockage Sécurisé au Repos

1. **Génération d'identité (`LocalIdentity`)** :
   - Au premier lancement, `IdentityKeyManager` génère une paire de clés de signature **`Ed25519`** (graine privée 32 octets, clé publique 32 octets) ainsi qu'une paire statique `X25519` de métadonnées.
   - Le **`NodeId` (128 bits / 16 octets)** du téléphone est dérivé de façon déterministe :
     $$\text{NodeId} = \text{SHA-256}(\text{Ed25519PublicKey})[0..15]$$
   - Il est donc impossible d'usurper le `NodeId` d'un pair sans posséder la clé privée `Ed25519` correspondante (sécurité pré-image 128 bits).
2. **Chiffrement au repos (`AndroidKeyStoreMasterKeyWrapper`)** :
   - Sur Android 12+ (`minSdk = 31`), `IdentityKeyManager` crée dans le TEE / matériel **`AndroidKeyStore`** une clé secrète `AES-256-GCM` non exportable (`alias = "com.dialmesh.security.identity_master_key_v1"`, `RandomizedEncryptionRequired = true`).
   - La graine privée `Ed25519` est chiffrée avec un IV aléatoire et authentifiée par GCM avant d'être persistée de manière atomique via `FileKeyBlobStore` (avec effacement par zéros lors d'une suppression).

---

## 3. Handshake Éphémère Mutuellement Authentifié (`X25519` + `Ed25519`)

Chaque appel établit une session cryptographique fraîche à **confidentialité persistante (*Forward Secrecy*)** en 3 messages (`PacketType.HANDSHAKE` — relayables de bout en bout à travers un relais B) :

1. **`HANDSHAKE_INIT` (Appelant A → Appelé C)** :
   - A génère un `SessionId` aléatoire (16 octets), une paire éphémère fraîche `X25519` $(esk_A, epk_A)$ et un nonce aléatoire $N_A$ (32 octets).
   - A signe le pré-transcript `(version, sessionId, nodeId_A, nodeId_C, epk_A, N_A)` avec sa clé privée d'identité `Ed25519` et envoie `INIT`.
2. **`HANDSHAKE_RESPONSE` (Appelé C → Appelant A)** :
   - C vérifie en temps constant que `nodeId_A == SHA-256(ikPub_A)[0..15]`, vérifie la signature `Ed25519` de A, applique la politique de confiance (`PeerTrustVerifier`), puis génère sa propre paire éphémère `X25519` $(esk_C, epk_C)$ et son nonce $N_C$ (32 octets).
   - C calcule le haché complet du transcript :
     $$H = \text{SHA-256}(\text{"DialMesh-v1-Handshake"} \parallel \text{ver} \parallel \text{sid} \parallel \text{id}_A \parallel \text{id}_C \parallel ik_A \parallel ik_C \parallel epk_A \parallel epk_C \parallel N_A \parallel N_C)$$
   - C calcule le secret partagé `X25519` $Z = \text{X25519}(esk_C, epk_A)$ (en rejetant tout secret nul selon la RFC 7748 §6.1), détruit immédiatement $esk_C$ en mémoire (`zeroize`), signe `(RESPONSE_TAG || H)` avec sa clé `Ed25519` et répond à A.
3. **`HANDSHAKE_CONFIRM` (Appelant A → Appelé C)** :
   - A vérifie `nodeId_C == SHA-256(ikPub_C)[0..15]`, la politique de confiance et la signature `Ed25519` de C sur $H$, calcule $Z = \text{X25519}(esk_A, epk_C)$, efface immédiatement $esk_A$ et $Z$ après dérivation, puis envoie `CONFIRM` signé sur `(CONFIRM_TAG || H)` afin que C confirme la possession active de la clé par A avant d'ouvrir la session.

### Séparation Directionnelle des Clés (`HKDF-SHA256`, RFC 5869)
À partir du secret éphémère $Z$ et du sel $H$ (transcript complet), chaque extrémité dérive deux clés de chaîne directionnelles distinctes de 256 bits :
- `chainKey_AtoC = HKDF-SHA256(ikm = Z, salt = H, info = "DialMesh-v1-InitiatorToResponder", len = 32)`
- `chainKey_CtoA = HKDF-SHA256(ikm = Z, salt = H, info = "DialMesh-v1-ResponderToInitiator", len = 32)`

Ainsi, `A.txKey == C.rxKey` et `C.txKey == A.rxKey`, empêchant toute attaque par réflexion (*reflection attack*).

---

## 4. Empreintes de Sécurité (`SafetyNumber`) & Politiques de Confiance

### Calcul du Code de Sécurité Symétrique à 60 Chiffres
Pour permettre à deux utilisateurs de vérifier visuellement ou oralement l'absence totale d'homme du milieu (MITM), `SafetyNumber.compute(pubA, pubB)` :
1. Trie lexicographiquement les deux clés publiques `Ed25519` de 32 octets afin que **A et C obtiennent exactement le même affichage**.
2. Applique **5 200 itérations de `SHA-256`** avec séparation de domaine `"DialMesh-SafetyNumber-v1"` sur deux blocs indépendants.
3. Formate le résultat en :
   - **Code numérique complet (60 chiffres)** : 12 groupes de 5 chiffres (`ex: 48291 03948 19283 ...`).
   - **Empreinte courte rétro (16 caractères hexadécimaux)** : `XXXX-XXXX-XXXX-XXXX` affichée sur l'écran d'appel.

### Politiques d'Authentification (`PrivacyAuthPolicy`)
- **`TOFU_TRUST_ON_FIRST_USE` (par défaut)** : épingle automatiquement la clé publique `Ed25519` d'un nouveau pair lors du premier échange réussi (`SecurityLevel.TOFU_AUTHENTICATED_E2EE`), et **bloque immédiatement avec alerte `UntrustedKeyChange` (`KeyMismatch`)** si ce même `NodeId` ou cette même adresse MAC Bluetooth présente ultérieurement une clé différente. Une fois l'empreinte validée par l'utilisateur, la session passe à `SecurityLevel.VERIFIED_E2EE`.
- **`STRICT_VERIFIED_ONLY`** : rejette tout appel provenant d'un pair dont l'empreinte n'a pas été préalablement marquée comme vérifiée par l'utilisateur (`SecurityLevel.UNVERIFIED_REJECTED`).

---

## 5. Chiffrement AEAD Multi-Sauts, Anti-Rejeu & Rotation de Clés

- **Chiffrement AEAD (`ChaCha20-Poly1305` par défaut, `AES-256-GCM` supporté)** :
  - Chaque paquet `CALL_REQUEST`, `CALL_ACCEPT`, `CALL_REJECT`, `CALL_END` et `AUDIO` est chiffré avec un nonce déterministe de 96 bits `(keyEpoch: Int32 BE, sequenceNumber: Int64 BE)` jamais réutilisé pour une même clé.
  - Les **58 octets d'`AAD`** (`version, type, sessionId, origin, destination, sequenceNumber`) authentifient l'en-tête de routage de bout en bout.
- **Fenêtre glissante anti-rejeu (`ReplayWindow` = 128 paquets)** :
  - Représentée par deux masques 64 bits (`lowMask`, `highMask`) sans allocation mémoire par paquet.
  - Rejette tout `seq <= highestSeq - 128` (`AncientSequence`) et tout paquet déjà reçu (`DuplicateReplay`).
  - **Invariant critique** : l'état de la fenêtre n'est muté (`commitVerified`) **qu'après** vérification cryptographique réussie du tag AEAD ; un attaquant injectant un faux paquet avec `seq = 999999999` ne peut donc jamais faire avancer la fenêtre ni provoquer un déni de service sur les trames légitimes.
- **Rotation automatique des clés (`Rekeying`)** :
  - Toutes les **`30 000` trames** (~10 minutes d'appel continu à 20 ms/trame) ou sur appel explicite `rekey()`, `E2eeSessionCipher` fait avancer l'époque `epoch + 1` via `HKDF-SHA256(currentChainKey, salt = epoch, info = "DialMesh-v1-Rekey")`.
  - Une fenêtre de grâce bornée (`128` paquets ou `5 secondes`) conserve temporairement la clé de réception `epoch - 1` pour absorber les paquets en vol réordonnés, puis écrase définitivement les octets de l'ancienne clé (`zeroize`).

---

## 6. Limites Résiduelles et Métadonnées Visibles par un Relais

Par transparence d'ingénierie, il convient de distinguer le contenu chiffré des métadonnées de routage :
- **Ce qu'un relais B ne peut JAMAIS voir ni altérer** : le son de la voix (Opus), le contenu de signalisation d'appel (nom affiché dans `CallRequestPayload`, paramètres négociés, motif de fin), les clés privées ou de session.
- **Ce qu'un relais B observe nécessairement pour router sur RFCOMM** : l'identifiant pseudonyme `origin` (`NodeId` 16 octets), `destination` (`NodeId` 16 octets), `sessionId`, le `PacketType` externe (`HANDSHAKE` / `AUDIO`), la taille des trames et leur cadence temporelle.


---

## 10. Audit de sécurité des transports BLE & GATT (DialMesh 2.0)

- **Annonces BLE non sensibles (8 octets)** : le PDU publicitaire BLE ne contient **jamais** de clé privée, de clé de session, ni de donnée audio. Seuls la version du format (`2`), un masque de capacités (`BluetoothCapabilityFlags`), les 4 premiers octets publics du `NodeId` (dérivé de `SHA-256(Ed25519Pub)`) et le ratio de slots RFCOMM sont diffusés.
- **Cloisonnement GATT** : le service GATT DialMesh (`8f54d1a2-...`) est strictement limité à la lecture de métadonnées publiques (`Identity`, `Capabilities`, `Status`) et à une signalisation de contrôle bornée (`<= 512 octets`). Aucun flux vocal ni secret cryptographique ne transite en clair sur GATT.
- **Intégrité du chiffrement vocal E2EE** : les appels vocaux continuent d'exiger le handshake authentifié 3 étapes (`Ed25519` + `X25519`) et le chiffrement `ChaCha20-Poly1305` (AAD 58 octets + anti-rejeu 128 paquets + rotation `HKDF-SHA256`) sur Bluetooth Classic RFCOMM.
- **Zéro permission `INTERNET` et zéro localisation GPS** : vérifié automatiquement par `AppModuleTest` et par `aapt2 dump permissions` sur l'APK final.
