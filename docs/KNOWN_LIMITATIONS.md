# Limites Physiques, Matérielles et Système Connues (DialMesh)

Conformément à une démarche d'ingénierie rigoureuse et transparente, ce document recense les limites physiques inhérentes à la radio **Bluetooth Classic RFCOMM**, aux contrôleurs Bluetooth des smartphones Android modernes et à l'environnement d'exécution sans infrastructure externe.

---

## 1. Portée Radio Physique & Nécessité d'une Chaîne Réelle de Téléphones

- **Portée directe d'un saut Bluetooth Classic (Classe 2 / Classe 1 mobile)** :
  - **En intérieur (murs en placo/béton, mobilier, corps humains à 2,4 GHz)** : typiquement **10 à 25 mètres** par saut.
  - **En champ libre dégagé (extérieur avec visibilité directe)** : typiquement **30 à 60 mètres** selon les antennes des appareils (ex: Samsung Galaxy S25).
- **Aucune « portée magique » hors chaîne physique** :
  - DialMesh n'utilisant ni Internet, ni Wi-Fi, ni réseau cellulaire, ni satellite, deux correspondants séparés de 100 mètres ne peuvent communiquer **que** s'il existe physiquement entre eux un ou plusieurs téléphones intermédiaires exécutant DialMesh avec le **Mode Relais explicitement activé** par leurs propriétaires (jusqu'à `DEFAULT_TTL_HOPS = 4` sauts).

---

## 2. Limite de Connexions RFCOMM Simultanées (Piconet / Scatternet Bluetooth Classic)

- Dans la spécification Bluetooth Classic BR/EDR, un maître de piconet ne peut adresser au maximum théorique que **7 esclaves actifs** simultanés.
- En pratique sur les puces combo Bluetooth/Wi-Fi des smartphones Android modernes, le contrôleur matériel et la pile Fluoride/Gabeldorsche soutiennent de manière fiable **3 à 4 liaisons RFCOMM simultanées à débit vocal continu**. Au-delà, l'ordonnanceur TDM du contrôleur refuse de nouveaux canaux ACL/RFCOMM ou dégrade fortement la gigue.
- **Comportement de DialMesh** :
  - `BluetoothConstants.DEFAULT_MAX_SIMULTANEOUS_CONNECTIONS` est fixé de manière réaliste à **`4`** (et `maxRelayConnections` configurable par l'utilisateur vaut **`3`** par défaut).
  - Si le contrôleur matériel refuse un slot supplémentaire avant ce plafond, `BluetoothConnectionManager` détecte dynamiquement la saturation (`dynamicSlotExhausted = true`), passe `canAcceptMoreConnections = false` et cesse immédiatement d'annoncer le téléphone comme relais disponible.

---

## 3. Latence Cumulée et Temps d'Antenne en Multi-Sauts

- Contrairement à un lien filaire full-duplex dédié, un téléphone relais Bluetooth Classic reçoit une trame sur la liaison RFCOMM amont (`A → B`) puis la réémet sur la liaison RFCOMM aval (`B → C`) en partageant la même bande ISM 2,4 GHz à saut de fréquence (AFH) :
  - **Appel direct (1 saut)** : latence typique de bout en bout d'environ **60 à 130 ms** (20 ms de trame Opus + tampon de gigue 40–60 ms + transit RFCOMM).
  - **Chaque saut relais supplémentaire** ajoute typiquement **35 à 85 ms** d'aller simple et divise la capacité radio disponible du nœud relais.
- Pour préserver l'interactivité d'une conversation téléphonique naturelle et éviter la congestion radio :
  - Le nombre maximal de sauts par défaut est borné à **`4 sauts`** (`3 relais` intermédiaires) ;
  - `AdaptiveBitrateController` plafonne automatiquement le débit d'encodage Opus à **`24 kbps`** sur 2 sauts et **`16 kbps`** sur 3 sauts ou plus.

---

## 4. Coexistence avec les Écouteurs Bluetooth Audio (HFP / SCO / BLE Audio)

- Connecter simultanément un casque sans fil Bluetooth HFP/SCO pendant que le téléphone maintient plusieurs sockets de données RFCOMM sollicite fortement l'ordonnanceur radio Bluetooth du téléphone (les créneaux synchrones SCO réservés à un casque Bluetooth réduisent drastiquement la bande passante asynchrone ACL allouée à RFCOMM et augmentent la gigue).
- Pour protéger la stabilité des appels RFCOMM et des relais multi-sauts, `AudioSessionManager` privilégie par défaut l'**écouteur téléphonique interne**, le **haut-parleur** ou un **casque filaire / USB-C**, le routage vers oreillette Bluetooth étant désactivé par défaut sauf activation explicite.

---

## 5. Découvrabilité Bluetooth & Appairage Système Android

- Pour protéger la vie privée des utilisateurs, Android interdit à toute application tierce de rendre le Bluetooth Classic détectable en permanence sans accord explicite de l'utilisateur via la boîte de dialogue système `BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE` (durée bornée à 120–300 secondes).
- Une fois deux téléphones **appairés une première fois** (`BOND_BONDED`), ils peuvent en revanche se reconnecter directement via RFCOMM sans avoir à relancer de fenêtre de découvrabilité publique, tant que l'application destinataire écoute sur `DialMeshRFCOMM`.

---

## 6. Gestion Agressive de l'Économie d'Énergie par les Constructeurs (OEM)

- Bien que DialMesh utilise proprement un `ForegroundService` conforme à Android 14–16 (`connectedDevice` en mode relais, `connectedDevice|microphone` en cours d'appel) et un `PARTIAL_WAKE_LOCK` borné à la session active, certaines surcouches constructeurs (notamment *Mise en veille profonde des applications* sur Samsung One UI, Xiaomi MIUI/HyperOS ou Honor MagicOS) peuvent tuer les services de premier plan après une longue période écran éteint si l'application est classée en batterie « Restreinte ».
- Pour un nœud destiné à servir de relais prolongé en poche ou sac à dos, il est recommandé de placer la batterie de l'application DialMesh sur **« Non restreinte »** dans les paramètres Android.

---

## 7. État des Tests Matériels dans l'Environnement de Build Courant

- Dans l'environnement de construction où le code source et l'APK ont été produits et vérifiés, aucun smartphone physique n'était raccordé en USB (`adb devices` vide).
- **Ce qui a été exécuté et prouvé automatiquement** : compilation complète des 11 modules + bibliothèque native C/C++ `libopus 1.5.2` alignée 16 Ko (`arm64-v8a` & `x86_64`), suites complètes de tests unitaires JUnit/Robolectric couvrant la cryptographie, le codec, le tampon de gigue, le synthétiseur 56K, le cadrage RFCOMM, le routage multi-sauts à 3 et 4 nœuds, la bascule sur panne de relais et l'opacité E2EE du relais.
- **Ce qui doit être validé sur téléphones réels par l'utilisateur** : l'appairage radio physique entre deux/trois Samsung Galaxy S25, l'acoustique micro/haut-parleur réelle (`AEC`/`NS` matériels) et la portée radio effective selon l'environnement selon [`TESTING_TWO_PHONES.md`](TESTING_TWO_PHONES.md) et [`TESTING_THREE_PHONES.md`](TESTING_THREE_PHONES.md).
