# Architecture Multi-Technologies Bluetooth — DialMesh 3.0

DialMesh 3.0 s'appuie sur une couche Bluetooth modulaire (`:bluetooth`) coordonnée par `BluetoothTransportManager`, capable d'inspecter les capacités matérielles réelles d'Android et de sélectionner le transport adapté sans jamais casser la liaison vocale **Bluetooth Classic RFCOMM** déjà validée en v1.0 entre le Samsung Galaxy S25 et le Xiaomi Redmi 13C.

---

## 1. Abstraction commune : `BluetoothTransport`

Toutes les couches de transport implémentent l'interface `com.dialmesh.bluetooth.BluetoothTransport` :

| Implémentation | Technologie | Voix temps réel | Découverte | Signalisation | Rôle dans DialMesh 2.0 |
|---|---|---:|---:|---:|---|
| `ClassicRfcommTransport` | Bluetooth Classic BR/EDR (`RFCOMM`) | **Oui** | Oui | Oui | **Transport principal** des appels vocaux Opus 1.5.2 chiffrés E2EE et du routage Mesh multi-sauts. |
| `BleAdvertisingTransport` | BLE Advertising & Scanning | Non | **Oui** | Non | Découverte basse consommation de nœuds DialMesh et diffusion de capacités non sensibles (8 octets). |
| `BleGattTransport` | BLE GATT Client + Server | Non | Non | **Oui** | Échange de métadonnées publiques, masque de capacités et paquets de contrôle/présence. |
| *(Non embarqué)* | Bluetooth Mesh (SIG) | Non | — | — | Étudié et volontairement non simulé : le standard SIG Mesh est inadapté au streaming vocal temps réel. |

> **Garantie stricte** : Un lien BLE GATT (`isSignalingOnly = true`) n'est **jamais** annoncé comme une connexion vocale établie.

---

## 2. UUID versionnés DialMesh v2

| Composant | UUID | Propriétés | Données transportées |
|---|---|---|---|
| Classic RFCOMM SDP | `8f54d1a1-6e58-4b92-9c56-5600d1a1be58` | Socket chiffré/authentifié | Trames binaires DialMesh v1/v2 (E2EE + Opus + Mesh) |
| BLE Service DialMesh v2 | `8f54d1a2-6e58-4b92-9c56-5600d1a1be58` | Primary GATT Service + ADV Filter | Découverte et contrôle BLE |
| GATT Identity | `8f54d1a3-6e58-4b92-9c56-5600d1a1be58` | `READ` | Résumé public (`DM2:<prefix8>:<nom>`) — **zéro clé privée** |
| GATT Capabilities | `8f54d1a4-6e58-4b92-9c56-5600d1a1be58` | `READ` | Masque 16 bits `BluetoothCapabilityFlags` |
| GATT Signaling | `8f54d1a5-6e58-4b92-9c56-5600d1a1be58` | `WRITE`, `NOTIFY` | Signalisation non vocale (<= 512 octets) |
| GATT Status | `8f54d1a6-6e58-4b92-9c56-5600d1a1be58` | `READ`, `NOTIFY` | Disponibilité relais et slots RFCOMM |

---

## 3. Format d'annonce BLE (8 octets non sensibles)

Encodé par `BleAdvertisementPayload` dans les Service Data du PDU publicitaire BLE (compatible 31 octets legacy) :

- **Octet 0** : Version du format (`2`)
- **Octet 1** : Masque de capacités (`CLASSIC_RFCOMM`, `BLE_ADVERTISING`, `BLE_GATT`, `RELAY_AVAILABLE`, `LE_AUDIO_SUPPORTED`)
- **Octets 2–5** : Préfixe public de 4 octets du `NodeId` (dérivé de `SHA-256(Ed25519Pub)`) — **aucune clé privée ni donnée sensible**
- **Octet 6** : Nibble haut = liaisons RFCOMM actives (`0..15`), nibble bas = liaisons RFCOMM max (`0..15`)
- **Octet 7** : Réservé (`0x00`)

---

## 4. Moteur de sélection intelligente (`BluetoothTransportManager`)

1. **Inspection matérielle réelle (`AndroidBluetoothHardwareInspector`)** : interroge `PackageManager` et `BluetoothAdapter` (API 31–36+) pour distinguer strictement `Disponible`, `Non pris en charge`, `Désactivé`, `Autorisation manquante`, `Erreur` et `Connecté`.
2. **Détection Dual Mode automatique** : fusionne les découvertes Classic BR/EDR, BLE Advertising et GATT par adresse MAC pour classer chaque appareil en `DUAL_MODE`, `CLASSIC_ONLY` ou `BLE_ONLY`.
3. **Préservation des liens stables** : un lien Classic RFCOMM actif est conservé prioritairement sans basculement intempestif (hystérésis `4 000 ms`).
4. **Séparation Transport vs Audio local** : A2DP, HFP/HSP et LE Audio (LC3) sont inspectés et gérés séparément en tant que **périphériques audio locaux** via `AudioSessionManager` (jamais confondus avec le transport réseau DialMesh).
