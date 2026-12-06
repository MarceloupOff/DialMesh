# Guide de Compilation, Alignement 16 Ko & Installation (Samsung Galaxy S25)

Ce guide détaille les prérequis exacts de compilation locale de **DialMesh**, les commandes Gradle de build et de test, la vérification de l'alignement ELF 16 Ko exigé par Android 15/16, ainsi que la procédure pas-à-pas d'installation sur **Samsung Galaxy S25** (ou tout smartphone Android 12+).

---

## 1. Prérequis de l'Environnement de Développement

| Composant | Version vérifiée dans le projet | Emplacement / Remarque |
| :--- | :--- | :--- |
| **JDK** | **JDK 21** (`21.0.13` LTS, cible bytecode JVM 17) | Configuré via `org.gradle.java.home` dans `gradle.properties` (ajustez ce chemin ou passez `-Dorg.gradle.java.home=...` selon votre machine) |
| **Gradle Wrapper** | **Gradle `9.1.0`** | Inclus dans `gradlew` / `gradlew.bat` (`gradle/wrapper/gradle-wrapper.properties`) |
| **Android Gradle Plugin** | **AGP `9.0.1`** | Support Kotlin intégré nativement (ne jamais ajouter `org.jetbrains.kotlin.android`) |
| **Kotlin** | **`2.3.20`** | Coroutines `1.10.2`, Serialization JSON `1.10.0`, Compose BOM `2026.03.01` |
| **Android SDK** | **`compileSdk = 36`**, **`targetSdk = 36`**, **`minSdk = 31`** (Android 12+) | Build-Tools `36.0.0` |
| **Android NDK** | **`28.2.13676358`** (NDK r28c LTS) | Compile nativement Xiph `libopus 1.5.2` en C/C++ avec alignement 16 Ko |
| **CMake** | **`3.22.1`** | Utilisé par `codec/src/main/cpp/CMakeLists.txt` |

> **Note sur `local.properties` et `gradle.properties`** :
> - Vérifiez que `local.properties` à la racine pointe vers votre SDK Android (`sdk.dir=C:\\Users\\<vous>\\AppData\\Local\\Android\\Sdk` sous Windows ou `/Users/<vous>/Library/Android/sdk` sous macOS / `~/Android/Sdk` sous Linux).
> - Si votre JDK 21 se trouve à un autre chemin que celui inscrit dans `gradle.properties`, mettez à jour la ligne `org.gradle.java.home=...` ou supprimez-la si `JAVA_HOME` pointe déjà vers un JDK 21.

---

## 2. Compilation de l'APK Debug et Exécution des Tests Unitaires

### Sous Windows (PowerShell)
```powershell
cd C:\DialMesh

# Compiler l'APK Debug complet (tous les 11 modules + JNI libopus arm64-v8a & x86_64)
.\gradlew.bat assembleDebug

# Exécuter l'intégralité des suites de tests unitaires JUnit / Robolectric
.\gradlew.bat testDebugUnitTest
```

### Sous Linux / macOS (Bash / Zsh)
```bash
cd /chemin/vers/DialMesh

./gradlew assembleDebug
./gradlew testDebugUnitTest
```

### Emplacement de l'APK Généré
Une fois `assembleDebug` terminé avec `BUILD SUCCESSFUL`, l'APK installable se trouve à :
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 3. Vérification de l'Alignement Mémoire 16 Ko (Android 15/16 & Galaxy S25)

Les appareils récents sous Android 15 et Android 16 (dont la gamme **Samsung Galaxy S25**) exigent que toutes les bibliothèques natives `.so` embarquées aient leurs segments ELF `LOAD` alignés sur **16 Ko (`0x4000`)**, faute de quoi l'installation ou le chargement `System.loadLibrary("dialmesh_opus")` échoue.

DialMesh compile le code source officiel **Xiph `libopus 1.5.2`** (`codec/third_party/opus-1.5.2`) avec NDK r28c et l'option d'édition de liens `-Wl,-z,max-page-size=16384`. Vous pouvez vérifier l'alignement binaire avec `llvm-readelf` fourni par le NDK :

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\ndk\28.2.13676358\toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe" -l `
  codec\build\intermediates\merged_native_libs\debug\mergeDebugNativeLibs\out\lib\arm64-v8a\libdialmesh_opus.so
```

Résultat attendu : chaque ligne `LOAD` affiche un alignement `0x4000` (16 384 octets) en fin de ligne.

---

## 4. Installation sur Samsung Galaxy S25 (et autres smartphones Android 12+)

### Méthode A — Installation directe par câble USB via `adb` (Recommandée)

1. Sur chaque Samsung Galaxy S25 :
   - Ouvrez **Paramètres → À propos du téléphone → Informations sur le logiciel** et appuyez **7 fois** sur **Numéro de version** pour activer les *Options de développement*.
   - Remontez dans **Paramètres → Sécurité et confidentialité → Bloqueur automatique (*Auto Blocker*)** :
     - **Important (One UI 6.1 / One UI 7 sur Galaxy S25)** : le *Bloqueur automatique* de Samsung est activé par défaut et bloque les commandes `adb` ainsi que les APK compilés localement hors Play Store. Désactivez temporairement **Bloqueur automatique** le temps du test.
   - Ouvrez **Paramètres → Options de développement** et activez **Débogage USB**.
2. Reliez le téléphone à l'ordinateur en USB et acceptez la boîte de dialogue *« Autoriser le débogage USB ? »* sur l'écran du téléphone.
3. Vérifiez la détection et installez l'APK :
   ```powershell
   adb devices
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```
4. Si Google Play Protect affiche un avertissement *« Application inconnue compilée pour le développement »*, appuyez sur **Plus de détails → Installer quand même**.

### Méthode B — Installation manuelle du fichier `app-debug.apk` (sans `adb`)

1. Copiez `app/build/outputs/apk/debug/app-debug.apk` sur les téléphones (par clé USB-C, câble MTP *Transfert de fichiers*, ou Quick Share préalable).
2. Désactivez temporairement **Paramètres → Sécurité et confidentialité → Bloqueur automatique** sur le Galaxy S25.
3. Ouvrez l'application **Mes fichiers** sur le téléphone, touchez `app-debug.apk`, autorisez *« Installer des applications inconnues »* pour *Mes fichiers* si demandé, puis appuyez sur **Installer**.

---

## 5. Permissions Android Requises et Justification Stricte

DialMesh respecte le principe du moindre privilège et **ne demande jamais la localisation GPS ni l'accès à Internet** :

| Permission Manifest | Demandée à l'exécution ? | Pourquoi elle est indispensable |
| :--- | :---: | :--- |
| `BLUETOOTH_CONNECT` | **Oui** (Android 12+) | Ouvrir des sockets Bluetooth Classic RFCOMM chiffrés avec les téléphones appairés ou détectés. |
| `BLUETOOTH_SCAN` (`neverForLocation`) | **Oui** (Android 12+) | Rechercher ponctuellement les téléphones DialMesh à portée Bluetooth **sans dériver ni accéder à la position géographique**. |
| `BLUETOOTH_ADVERTISE` | **Oui** (Android 12+) | Rendre temporairement le téléphone détectable par les pairs proches ou lorsqu'il agit comme relais consenti. |
| `RECORD_AUDIO` | **Uniquement lors d'un appel** | Capturer la voix au microphone pendant un appel actif (jamais requise ni utilisée pour le mode relais seul). |
| `POST_NOTIFICATIONS` | **Oui** (Android 13+) | Afficher la notification persistante d'appel chiffré ou de relais actif avec les boutons rapides **Raccrocher** et **Arrêter le relais**. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_MICROPHONE` | Déclaratives (Manifest) | Maintenir la liaison RFCOMM, l'audio temps réel ou le relais actif lorsque l'écran s'éteint. |
| `MODIFY_AUDIO_SETTINGS`, `WAKE_LOCK` | Déclaratives (Manifest) | Basculer proprement entre écouteur interne et haut-parleur (`MODE_IN_COMMUNICATION`) et éviter la mise en veille CPU en cours d'appel. |
| `INTERNET` / `ACCESS_FINE_LOCATION` | **ABSENTES** | **Aucune permission réseau IP ni GPS n'est présente dans l'APK.** |

### Recommandation Batterie One UI (Samsung Galaxy S25) pour un Relais Prolongé
Si un téléphone doit servir de relais Bluetooth écran éteint pendant une longue durée :
- Allez dans **Paramètres → Applications → DialMesh → Batterie** et sélectionnez **Non restreinte** afin d'éviter que le gestionnaire agressif *Deep Sleeping Apps* de One UI ne suspende la radio RFCOMM en arrière-plan.
