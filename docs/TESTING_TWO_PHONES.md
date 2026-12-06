# Protocole de Test Terrain — TEST A : Appel Direct entre 2 Téléphones

Ce guide fournit la procédure expérimentale complète et reproductible pour valider **TEST A** sur matériel physique réel (notamment **Samsung Galaxy S25 sous Android 17** ↔ **Xiaomi Redmi 13C sous Android 15**, ou tout couple de smartphones Android 12+ `minSdk = 31`).

---

## 1. Objectif du TEST A

Valider de bout en bout, **en mode avion / sans Internet / sans Wi-Fi / sans carte SIM**, un appel vocal bidirectionnel chiffré (`ChaCha20-Poly1305` + `Opus 1.5.2`) directement sur une liaison **Bluetooth Classic RFCOMM** 1-saut (`Téléphone A ↔ Téléphone B`), incluant :
1. Octroi des permissions Bluetooth modernes Android 12+ sans localisation GPS ;
2. Découverte Bluetooth Classic + BLE Dual Mode, appairage / ouverture de session RFCOMM confirmée par `HELLO` ;
3. Comportement **silencieux par défaut** (zéro son de modem 56K, zéro faux bip Bluetooth) ;
4. Vérification croisée du code de sécurité E2EE à 60 chiffres (`SafetyNumber`) ;
5. Intelligibilité vocale temps réel, commandes Muet / Haut-parleur, et reconnexion automatique après coupure temporaire.

---

## 2. Préparation Matérielle avant le Test

1. **Installation de l'APK** : installez `app/build/outputs/apk/debug/app-debug.apk` sur le **Téléphone A** et le **Téléphone B** en suivant [`BUILD_AND_INSTALL.md`](BUILD_AND_INSTALL.md).
2. **Isolation réseau stricte (preuve du fonctionnement hors ligne)** :
   - Activez le **Mode Avion** sur A et B (coupe 4G/5G et Wi-Fi).
   - Réactivez **uniquement le Bluetooth** dans le volet rapide Android sur A et B (laissez le Wi-Fi et les données mobiles **désactivés**).
3. **Positionnement initial** : placez A et B à **2 à 5 mètres** l'un de l'autre (assez proches pour un signal RFCOMM optimal, mais suffisamment espacés dans la pièce pour éviter l'effet Larsen acoustique lors des tests sur haut-parleur).

---

## 3. Déroulement Pas-à-Pas

### Étape 1 — Configuration initiale & Permissions
1. Lancez **DialMesh** sur A et B.
2. Ouvrez l'onglet **Paramètres** :
   - Sur A, définissez le nom du nœud : `Galaxy-S25`.
   - Sur B, définissez le nom du nœud : `Redmi-13C`.
   - Vérifiez que **Notifications sonores** est désactivé (silencieux par défaut), **Découverte BLE** activé, et **Qualité audio Opus** sur `20 kbps Équilibré`.
3. Revenez sur **Accueil** et accordez les permissions Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`) ainsi que `POST_NOTIFICATIONS`.
   - **Vérification** : aucune demande de permission de localisation (`Position`) ne doit jamais apparaître.

### Étape 2 — Détection Bluetooth Classic & Connexion RFCOMM
1. Sur le **Téléphone B**, appuyez sur **Rendre détectable** (acceptez la boîte système Android rendant B détectable pendant 120 secondes).
2. Sur le **Téléphone A**, ouvrez **Accueil** ou **Appareils**, puis appuyez sur **Rechercher** :
   - La recherche s'arrête automatiquement au bout de `12 s` (protection batterie).
   - `TERMINAL-B` apparaît dans la liste des appareils détectés.
3. Appuyez sur **Connecter** en face de `TERMINAL-B` (validez la demande d'appairage système Bluetooth Classic si les deux téléphones n'étaient pas encore jumelés).
4. **Critère de réussite** :
   - L'état passe à **`Connecté`** uniquement après réussite du socket RFCOMM **et** échange `HELLO`.
   - Le `NodeId` court (`XXXX-XXXX`) de B s'affiche sur A, et réciproquement celui de A sur B.

### Étape 3 — Appel Sortant, Séquence 56K & Acceptation Explicite
1. Sur le **Téléphone A**, appuyez sur **Appeler** en face de `TERMINAL-B` (accordez `RECORD_AUDIO` au premier appel).
2. Observez et écoutez la progression réelle sur A :
   - Phase `OFF_HOOK_DIAL_TONE` : tonalité 350/440 Hz + salve DTMF générée à partir du `NodeId` de B ;
   - Phase `HANDSHAKE_ANSAM` (`NEGOTIATING_E2EE_HANDSHAKE`) : échange authentifié `X25519` + signatures `Ed25519` ;
   - Phase `TRAINING_SCRAMBLER` (`DIALING_OUTGOING`) : attente de réponse de B.
3. Sur le **Téléphone B** :
   - Une bannière / écran d'appel entrant affiche `TERMINAL-A`, son `NodeId`, son empreinte courte E2EE et les boutons **Accepter** / **Refuser**.
   - **Vérification sécurité** : B ne décroche **jamais** automatiquement.
4. Sur **B**, appuyez sur **Accepter** (et accordez `RECORD_AUDIO` si c'est le premier appel de B).
5. **Critère de réussite** :
   - A joue l'accord final **`SYNC_CONFIRM`** à cet instant précis (et jamais avant).
   - Les deux écrans passent à **`Appel chiffré actif`** (`ACTIVE_CALL`), le chronomètre `MM:SS` démarre, et l'indicateur de route affiche **`Direct (0 relais, 1 saut)`**.

### Étape 4 — Vérification de l'Empreinte E2EE (`SafetyNumber`)
1. Depuis l'écran **Appareils** ou l'indicateur de sécurité d'appel, affichez le **Code de sécurité E2EE (60 chiffres)** sur A et sur B.
2. Comparez visuellement les 12 groupes de 5 chiffres et l'empreinte courte `XXXX-XXXX-XXXX-XXXX`.
3. **Critère de réussite** : les 60 chiffres sont **strictement identiques** sur A et B. Cochez *Marquer comme vérifié* → le niveau passe à `VERIFIED_E2EE`.

### Étape 5 — Qualité Vocale, Muet, Haut-Parleur & Arrière-Plan
1. Parlez alternativement puis simultanément dans A et B :
   - Vérifiez la clarté vocale, la faible latence ressentie (< 150 ms en direct) et l'animation en direct des VU-mètres `TX` / `RX`.
2. Sur A, activez **Muet** : parlez dans A → vérifiez qu'aucun son n'est restitué sur B et que le VU-mètre émis tombe au silence. Désactivez **Muet** → la voix reprend immédiatement.
3. Basculez **Écouteur ↔ Haut-parleur** sur B : vérifiez le changement immédiat de sortie audio.
4. Verrouillez l'écran de A et de B pendant 30 secondes tout en continuant à parler :
   - Grâce à `DialMeshForegroundService` (`connectedDevice|microphone`), la conversation continue sans coupure.

### Étape 6 — Test de Perte Temporaire & Reconnexion / Fin Propre
1. Éloignez temporairement B hors de portée Bluetooth (ex: > 25–30 m derrière plusieurs murs porteurs) ou désactivez le Bluetooth sur B pendant 3 secondes :
   - A détecte la perte de liaison sans planter (`RECONNECTING` ou fin propre après le délai de grâce `10 s` avec tonalité `CONNECTION_FAILED`).
   - Sur l'onglet **Diagnostic**, vérifiez le RTT mesuré, le taux de perte et l'absence totale de clés ou d'octets audio dans les journaux.
2. Appuyez sur **Raccrocher** (sur l'écran ou depuis le bouton de la notification Android) :
   - Les deux téléphones repassent proprement à `IDLE` et l'indicateur vert d'accès micro d'Android (point vert en haut à droite sur Galaxy S25) **s'éteint immédiatement**.

---

## 4. Grille de Validation TEST A

| Point de contrôle | Attendu | Résultat (OK / KO) | Mesure relevée |
| :--- | :--- | :---: | :--- |
| Absence Wi-Fi / 4G / 5G / SIM | Mode Avion + Bluetooth seul actif | `[ ]` | — |
| Aucune permission GPS demandée | Uniquement Scan/Connect/Advertise/Audio/Notif | `[ ]` | — |
| Session confirmée par `HELLO` | État `Connecté` après vérification `NodeId` | `[ ]` | Temps d'étab. : ___ s |
| Son 56K synchronisé | `SYNC_CONFIRM` joué uniquement après *Accepter* | `[ ]` | — |
| Symétrie `SafetyNumber` (60 chiffres) | Identique caractère pour caractère sur A et B | `[ ]` | Empreinte : `____-____` |
| Voix bidirectionnelle Opus 16 kHz | Intelligible, stable, sans écho gênant | `[ ]` | RTT : ___ ms / Perte : ___ % |
| Libération immédiate du micro | Point vert Android éteint dès `Raccrocher` | `[ ]` | — |
