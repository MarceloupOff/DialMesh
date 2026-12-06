# Protocole de Test Terrain — TESTS B, C & D : Relais Multi-Sauts, Panne de Relais & Liaison Dégradée

Ce guide décrit les protocoles d'essais physiques sur **3 téléphones (ou 4 téléphones pour le basculement alternatif)** permettant de valider sur le terrain :
- **TEST B** : Appel chiffré de bout en bout entre **A** et **C** hors de portée directe via un téléphone **Relais B** consenti (`A ↔ B ↔ C`) ;
- **TEST C** : Perte soudaine ou arrêt d'urgence du **Relais B** en cours d'appel (bascule vers un second relais **D** ou fermeture propre sans crash) ;
- **TEST D** : Comportement du codec Opus (`FEC`/`PLC`), du tampon de gigue adaptatif et du routeur sous atténuation radio / pertes de paquets.

---

## 1. Configuration Physique & Topologie (`A ↔ B ↔ C`)

### Matériel requis
- **3 smartphones Android 12+** (ex: trois Samsung Galaxy S25, ou deux S25 en extrémités A/C et un smartphone Android 12+ en relais central B).
- *(Optionnel pour la variante bascule de TEST C)* : un 4ᵉ smartphone **D** placé parallèlement à **B**.
- Tous les téléphones en **Mode Avion + Bluetooth uniquement activé** (aucun Wi-Fi, aucune SIM, aucun partage de connexion).

### Placement géométrique pour garantir l'absence de lien direct A ↔ C
En intérieur (bureaux, couloir coudé ou murs en béton), la portée Bluetooth Classic utile est typiquement de **10 à 25 mètres** :
1. Placez **Téléphone A** (`APPELANT-A`) à une extrémité du bâtiment (Pièce 1).
2. Placez **Téléphone C** (`APPELE-C`) à l'autre extrémité (~25–35 mètres ou derrière 2–3 murs porteurs / angle de couloir).
3. **Vérification préalable indispensable** : avant d'allumer B, lancez une recherche depuis A vers C et vérifiez que **A ne peut PAS se connecter directement à C** (`Échec de liaison Bluetooth RFCOMM`).
4. Placez ensuite **Téléphone B** (`RELAIS-B`) à mi-chemin (~10–15 m de A et ~10–15 m de C), avec au moins **> 20 % de batterie** (ou branché sur batterie externe).

---

## 2. TEST B — Appel Vocal Chiffré à Travers le Relais B (`2 sauts`)

### Étape 1 — Vérification du Refus par Défaut (Sans Consentement)
1. Sur **Téléphone B**, ouvrez l'écran **Relais** et vérifiez que **Activer le mode relais** est **désactivé par défaut** (`false`).
2. Connectez A ↔ B et B ↔ C en RFCOMM depuis l'écran **Appareils**.
3. Vérifiez sur A (écran **Appareils** / **Diagnostic**) que C **n'apparaît pas** comme joignable via B tant que le propriétaire de B n'a pas activé le mode relais.

### Étape 2 — Activation Consentie du Mode Relais sur B
1. Sur **Téléphone B**, ouvrez l'écran **Relais** et activez **Activer le mode relais** :
   - La notification persistante Android `Relais Bluetooth actif…` apparaît sur B (`FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` uniquement — **pas** d'accès microphone).
   - `RELAIS-B` diffuse aussitôt `RELAY_STATUS(relayEnabled = true)` et `ROUTE_ADVERTISEMENT` à ses voisins.
2. En moins de quelques secondes, sur **Téléphone A** :
   - Dans **Appareils**, `APPELE-C` apparaît avec le badge **`Accessible via relais (2 sauts)`** via `RELAIS-B`.
   - Dans **Diagnostic**, la table de routage de A affiche `dst=APPELE-C via=RELAIS-B hops=2`.

### Étape 3 — Appel Chiffré de Bout en Bout A → B → C
1. Sur **Téléphone A**, appuyez sur **Appeler** vers `APPELE-C`.
2. **Contrôles stricts de confidentialité et d'ergonomie sur le Relais B** :
   - B **ne sonne pas** (aucun écran d'appel entrant ne s'affiche sur B) ;
   - Le point vert confidentialité microphone d'Android sur B reste **totalement éteint** ;
   - Sur l'écran **Relais** de B, le compteur de sessions relayées passe à `1` et les compteurs `Paquets relayés` / `Octets relayés` s'incrémentent.
3. Sur **Téléphone C**, l'appel entrant de `APPELANT-A` s'affiche avec son `NodeId` et son empreinte `SafetyNumber`. Appuyez sur **Accepter**.
4. **Critères de réussite sur A et C** :
   - A joue `SYNC_CONFIRM`, A et C passent en `Appel chiffré actif` ;
   - L'écran **Appel** sur A et C affiche clairement la route **`VOUS → [RELAIS-B] → CORRESPONDANT`** avec **`1 relais (2 sauts)`** ;
   - Les 60 chiffres du **`SafetyNumber`** comparés entre A et C sont **100 % identiques** (prouvant l'absence de déchiffrement ou de MITM par B) ;
   - La voix bidirectionnelle entre A et C est claire et intelligible malgré l'absence totale de lien radio direct entre A et C.

---

## 3. TEST C — Perte du Relais B & Arrêt d'Urgence en Cours d'Appel

### Scénario C1 — Bouton d'Arrêt d'Urgence sur B (3 téléphones, sans route de secours)
1. Pendant qu'un appel actif A ↔ B ↔ C est établi, sur le **Téléphone B**, appuyez sur le bouton rouge **`ARRÊTER IMMÉDIATEMENT LE RELAIS`** (ou sur *Arrêter le relais* dans la notification Android de B).
2. **Comportement attendu** :
   - B coupe instantanément tout transfert tiers, vide sa table de sessions relayées et diffuse `RELAY_STATUS(relayEnabled = false)` à A et C sans aucun crash ;
   - A et C invalident immédiatement la route passant par B, passent brièvement en `RECONNECTING` (`ROUTE_REQUEST`), puis — en l'absence d'autre relais à portée — terminent proprement l'appel après le délai de grâce (`10 s`) avec le motif `Perte de liaison / relais hors de portée` et la tonalité `CONNECTION_FAILED`, en libérant micro et ressources audio.

### Scénario C2 — Basculement Automatique vers un Second Relais D (4 téléphones en losange)
1. Activez le mode relais sur **B** et sur un 4ᵉ téléphone **D** (tous deux reliés en RFCOMM à A et à C).
2. Lancez l'appel A → C (qui passe initialement par le meilleur relais, par ex. B).
3. Éteignez brusquement le Bluetooth de B (ou appuyez sur `ARRÊTER IMMÉDIATEMENT LE RELAIS` sur B).
4. **Comportement attendu** :
   - `MeshRouter` sur A et C bascule **immédiatement sans délai d'hystérésis** vers `nextHop = RELAIS-D` ;
   - Le flux chiffré `E2eeSessionCipher` continue sur la même session entre A et C via D sans nouveau handshake requis et sans interruption de l'application.

---

## 4. TEST D — Liaison Radio Instable, Pertes & Adaptation Dynamique

1. Pendant un appel actif (direct A ↔ B ou relayé A ↔ B ↔ C), éloignez progressivement l'un des téléphones jusqu'à la limite de portée Bluetooth (~18–25 m derrière un obstacle) pour provoquer de la gigue et 5 à 15 % de pertes radio.
2. Observez l'écran **Appel** et l'écran **Diagnostic** :
   - **`AdaptiveBitrateController`** abaisse automatiquement le débit cible Opus (ex: de `20 kbps` ou `32 kbps` vers `16 kbps` puis `12 kbps`) et relève `expectedLossPercent` pour renforcer la redondance **FEC intra-bande** ;
   - **`AdaptiveJitterBuffer`** augmente sa profondeur cible (ex: de `40–60 ms` vers `100–160 ms`) afin d'absorber la gigue sans coupures métalliques, tout en plafonnant strictement à `500 ms` ;
   - Les compteurs `FEC` / `PLC` récupèrent les trames manquantes sans crash ni gel de l'interface ;
   - Lorsque vous vous rapprochez à nouveau à 3 mètres, après la fenêtre de maintien (`upgradeHoldWindowMs = 4 s` / confirmation `3 s`), le débit Opus remonte progressivement et la route reste stable sans effet de battement (*anti-flapping*).

---

## 5. Feuille de Relevé Terrain (TESTS B, C & D)

| Test | Configuration | Métrique observée (RTT / Sauts / Débit Opus) | B sonne / ouvre micro ? | Résultat (OK / KO) |
| :--- | :--- | :--- | :---: | :---: |
| **B.1** | Relais B désactivé (`false`) | 0 paquet transféré (`droppedConsent > 0`) | Non / Non | `[ ]` |
| **B.2** | Appel A ↔ B ↔ C actif | `hops = 2`, RTT : ___ ms, Débit : ___ kbps | **Non / Non** | `[ ]` |
| **C.1** | Arrêt immédiat sur B (3 tél.) | Arrêt propre sans crash après délai de grâce | Non / Non | `[ ]` |
| **C.2** | Coupure B avec relais D actif | Bascule immédiate vers D, appel maintenu | Non / Non | `[ ]` |
| **D** | Limite de portée (~20 m) | Adaptation débit 12–20 kbps + FEC/PLC actifs | — | `[ ]` |
