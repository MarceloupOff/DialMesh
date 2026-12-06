# DialMesh 3.1 — Architecture & Protocole de Messagerie Hors Ligne

## 1. Vue d'ensemble

DialMesh **3.1.0** (`versionCode = 5`) ajoute le module indépendant **`:messaging`** au graphe acyclique à 12 modules (`:diagnostics` → `:storage`, `:protocol`, `:codec`, `:audio` → `:security`, `:bluetooth` → `:routing` → `:relay` → `:call`, `:messaging` → `:app`).

- **Transport exclusif** : **Bluetooth Classic (BR/EDR RFCOMM)** via `BluetoothConnectionManager`. **BLE GATT ne transporte jamais le contenu des messages** (réservé à la découverte et à la signalisation).
- **Coexistence appels / messages** : `MessagingEngine` temporise les envois en file (`35 ms`) lorsqu'un appel vocal Opus est actif (`CallPhase != IDLE`) afin de préserver la priorité des trames audio 20 ms.
- **Zéro Internet, zéro localisation, zéro log en clair** : le texte des messages n'est jamais écrit dans `DialMeshLogger`.

---

## 2. Extensions du protocole binaire (`:protocol`)

Trois types de paquets rétro-compatibles (`0x10..0x12`, tous `isRelayable = true`, protégés par CRC32 et `HopGuard`) :

| Type | Code | Rôle |
|---|---|---|
| `TEXT_MESSAGE` | `0x10` | Enveloppe de message texte chiffrée E2EE (`<= 2048 B`, texte UTF-8 max `1200 B`) |
| `MESSAGE_ACK` | `0x11` | Accusé authentifié et signé Ed25519 (`1 = DELIVERED`, `2 = READ`, `122 B`) |
| `MESSAGE_KEY_EXCHANGE` | `0x12` | Échange signé Ed25519 des clés **publiques** (`Ed25519` + `X25519` statique, zéro clé privée) |

---

## 3. Chiffrement de bout en bout (`MessageCrypto`)

Réutilise exclusivement les primitives standards auditées de `:security` (`CryptoPrimitives` + `LocalIdentity` protégé par `AndroidKeyStore` AES-256-GCM) :

1. **Accord de clé** : **X25519 (RFC 7748)** éphémère-statique (nouvelle paire X25519 éphémère par message).
2. **Dérivation** : **HKDF-SHA256 (RFC 5869)** lié à `(messageId || senderNodeId || recipientNodeId)`.
3. **Chiffrement authentifié** : **ChaCha20-Poly1305 (RFC 8439)** avec nonce aléatoire 96 bits et AAD canonique de 97 octets (`version || messageId || senderNodeId || recipientNodeId || sentAt || expiresAt || ephPub`).
4. **Signature expéditeur** : **Ed25519 (RFC 8032)** sur `SHA-256("DialMesh-Msg-Sig-v1" || AAD || nonce || ciphertext)`, vérifiée **avant** tout déchiffrement.
5. **Anti-rejeu & expiration** : chaque `messageId` (128 bits aléatoires) est persisté dans `seen_message_ids` ; toute enveloppe dont `now > expiresAtEpochMs` est rejetée (`MessageExpiredException`).

---

## 4. Stockage local SQLite & Migrations (`SqliteMessageStore`)

Base SQLite native (`dialmesh_messaging.db`, schéma versionné `v2`, zéro dépendance tierce) :
- `conversations`, `messages`, `outbound_queue`, `seen_message_ids` (v1)
- `relay_spool` + index `idx_relay_spool_dest` ajoutés par la migration `v1 → v2` (`DialMeshMessagingDbHelper.applyMigrationV1ToV2`), vérifiée par test Robolectric.

---

## 5. Relais différé sécurisé (Store-and-Forward)

- **Désactivé par défaut** (`relayModeEnabled = false`, `relayStoreAndForwardEnabled = false`).
- **Opaques E2EE** : le relais ne reçoit aucune clé privée et n'inspecte que l'en-tête externe (`messageId`, `expiresAt`).
- **Bornes strictes** : max `64` enveloppes, max `256 Ko`, rétention configurable (`15 min`, `1 h`, `6 h`, `24 h`), purge automatique des enveloppes expirées.

---

## 6. Protocole de tests physiques : Samsung Galaxy S25 (`SM-S931B`) ↔ Xiaomi Redmi 13C

1. **Préparation** : installer `app-debug.apk` (`3.1.0`, `versionCode 5`) sur les deux téléphones ; accorder les permissions Bluetooth (et Micro pour les tests de coexistence voix).
2. **Échange de clés & envoi direct** : ouvrir *Appareils*, connecter S25 ↔ Redmi 13C en RFCOMM, ouvrir l'onglet *Messages* → *Nouveau* → sélectionner le pair, envoyer 3 messages texte. Vérifier le passage `En attente` → `Envoyé` → `Reçu` (`DELIVERED`).
3. **Accusé de lecture réel** : ouvrir la conversation sur le destinataire ; vérifier le passage à `Lu` (`READ`) chez l'expéditeur (uniquement si *Accusés de lecture* est activé).
4. **Persistance après redémarrage** : forcer l'arrêt des deux applications (ou redémarrer les téléphones), rouvrir *Messages* ; vérifier que les conversations, messages, horodatages et statuts sont intacts.
5. **Reprise après interruption Bluetooth** : désactiver le Bluetooth sur le Redmi 13C, envoyer un message depuis le S25 (vérifier le statut `En attente` et `1 en file`), réactiver le Bluetooth et reconnecter RFCOMM ; vérifier la livraison automatique (`Reçu`) sans doublon.
6. **Coexistence appel vocal + messagerie** : lancer un appel vocal chiffré S25 ↔ Redmi 13C et envoyer un message texte pendant l'appel ; vérifier l'absence de coupure audio et la bonne réception du message.
