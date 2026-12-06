# Tableau de Compatibilité — DialMesh 3.0

## 1. Compatibilité Android

| Version Android | Niveau API | Support DialMesh 3.0 | Notes techniques |
|---|---:|---|---|
| Android 12 / 12L | 31–32 | **Supporté** (`minSdk = 31`) | Permissions Bluetooth granulaires sans localisation (`neverForLocation`), `setCommunicationDevice`, `Ed25519`/`X25519`. LE Audio non disponible sur API < 33. |
| Android 13 | 33 | **Supporté** | Ajout `POST_NOTIFICATIONS`, détection native `isLeAudioSupported()` (selon matériel). |
| Android 14 | 34 | **Supporté** | Typage strict Foreground Service (`connectedDevice` en relais seul, `connectedDevice|microphone` uniquement en appel actif). |
| **Android 15** *(ex. Xiaomi Redmi 13C)* | 35 | **Supporté & validé RFCOMM (v1.0)** | Alignement ELF 16 Ko (`0x4000`) sur `libdialmesh_opus.so`. BLE + GATT disponibles selon chipset. |
| **Android 16 / 17** *(ex. Samsung Galaxy S25)* | 36+ | **Cible prioritaire** (`targetSdk = 36`) | Alignement ELF 16 Ko vérifié, One UI Dark/Light, détection matérielle LE Audio (LC3), 2M PHY / Extended Advertising. |

---

## 2. Matrice des technologies Bluetooth

| Technologie | Implémentée dans DialMesh 2.0 | Transport vocal ? | Comportement si indisponible |
|---|---|---|---|
| **Bluetooth Classic (BR/EDR)** | Oui (Production) | Oui (via RFCOMM) | Affiche `Non pris en charge` ou `Désactivé` ; appel vocal bloqué proprement. |
| **RFCOMM (SPP)** | Oui (Production, v1 & v2) | **Oui (Principal)** | Erreur journalisée, reconnexion contrôlée avec backoff exponentiel. |
| **BLE Advertising & Scan** | Oui (Production) | Non (Découverte) | Dégradation gracieuse sur découverte Classic seule ; jamais d'erreur bloquante. |
| **BLE GATT Client & Server** | Oui (Production) | Non (Signalisation) | Utilisé pour capacités/statut ; ne bloque jamais RFCOMM. |
| **Bluetooth Dual Mode** | Oui (Détection auto) | Oui si Classic présent | Appareils `BLE_ONLY` limités à la signalisation GATT (bouton appel vocal désactivé). |
| **Bluetooth Mesh (SIG)** | **Non embarqué** (Étudié) | Non | Affiché honnêtement `Non pris en charge` ; routage Mesh applicatif E2EE actif sur RFCOMM. |
| **A2DP / HFP / HSP** | Détection + routage audio local | Périphérique local uniquement | Géré par `AudioSessionManager` ; HFP désactivé par défaut pour préserver la bande passante RFCOMM. |
| **LE Audio (LC3)** | Détection API 33+ + routage local si supporté | Périphérique local uniquement | Affiché `Non pris en charge` si `isLeAudioSupported() != FEATURE_SUPPORTED`. |

---

## 3. Matrice inter-appareils cibles

| Paire / Topologie | Transport voix | Découverte | État de validation |
|---|---|---|---|
| **Samsung Galaxy S25 (Android 17) ↔ Xiaomi Redmi 13C (Android 15)** | Classic RFCOMM + Opus 1.5.2 + E2EE | Classic + BLE Dual Mode | Liaison RFCOMM v1.0 validée physiquement par l'utilisateur ; régression v3.0 **non encore testée physiquement** (à valider après installation de l'APK 3.0). |
| **Topologie 3 téléphones (A ↔ Relais B ↔ C)** | Classic RFCOMM multi-sauts E2EE | Classic + BLE | Validée en tests d'intégration simulés (`CallModuleTest` TEST B/C/D) ; à valider physiquement sur 3 téléphones. |
