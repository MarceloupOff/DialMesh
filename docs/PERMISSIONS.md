# Audit des Permissions Android — DialMesh 3.0

## 1. Principe de moindre privilège

DialMesh 3.0 ne demande **que** les permissions techniquement indispensables à la communication vocale autonome par Bluetooth :

- **ZÉRO permission `android.permission.INTERNET`** (aucune connexion serveur, aucune télémétrie distante).
- **ZÉRO permission de localisation (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`)** grâce à `minSdk = 31` et `android:usesPermissionFlags="neverForLocation"` sur `BLUETOOTH_SCAN`.

---

## 2. Liste exhaustive des permissions déclarées

| Permission | API | Justification technique | Moment de la demande |
|---|---|---|---|
| `BLUETOOTH_SCAN` (`neverForLocation`) | 31+ | Découverte Bluetooth Classic et scan BLE des nœuds DialMesh à proximité. | Au premier scan ou depuis l'écran d'accueil / Bluetooth. |
| `BLUETOOTH_CONNECT` | 31+ | Ouverture des sockets RFCOMM, lecture des appareils appairés, serveur/client BLE GATT et inspection A2DP/HFP/LE Audio. | Au premier lancement ou avant toute connexion. |
| `BLUETOOTH_ADVERTISE` | 31+ | Visibilité Classic (`ACTION_REQUEST_DISCOVERABLE`) et annonce BLE non sensible (8 octets). | À la demande de visibilité ou d'activation BLE Advertising. |
| `RECORD_AUDIO` | 31+ | Capture du microphone via `AudioRecord` **uniquement pendant un appel vocal actif**. Jamais demandée en mode relais seul. | Uniquement lorsque l'utilisateur lance ou accepte un appel. |
| `MODIFY_AUDIO_SETTINGS` | 31+ | Passage en `MODE_IN_COMMUNICATION` et sélection du périphérique audio local (écouteur, haut-parleur, USB-C, casque). | Automatique (permission normale). |
| `FOREGROUND_SERVICE` | 31+ | Maintien d'un appel actif ou d'un relais autorisé écran éteint. | Automatique (permission normale). |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | 34+ | Service de premier plan actif pour la liaison Bluetooth (relais ou appel). | Automatique (déclarée dans le manifeste). |
| `FOREGROUND_SERVICE_MICROPHONE` | 34+ | Utilisée **exclusivement** lorsqu'un appel vocal actif utilise le microphone (jamais demandée en mode relais seul). | Automatique (déclarée dans le manifeste, activée dynamiquement). |
| `POST_NOTIFICATIONS` | 33+ | Notification persistante avec actions rapides *Raccrocher* et *Arrêter relais*. | Avec la demande de permissions Bluetooth. |
| `WAKE_LOCK` | 31+ | Maintien partiel du processeur pendant un appel vocal actif (libéré dès la fin d'appel). | Automatique (permission normale). |

---

## 3. Sécurité des nouveaux transports BLE / GATT

- Les annonces BLE ne diffusent **jamais** de clé privée, de clé de session ni de donnée audio.
- Le service GATT expose uniquement le résumé public d'identité, le masque de capacités et un canal de signalisation borné (<= 512 octets).
- Toute communication vocale reste protégée de bout en bout par `Ed25519` + `X25519` + `ChaCha20-Poly1305` + anti-rejeu 128 paquets sur RFCOMM.
