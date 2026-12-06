package com.dialmesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Inspects real Android & hardware Bluetooth capabilities without fabricating support.
 */
interface BluetoothHardwareInspector {
    fun inspect(
        activeRfcommPeerCount: Int = 0,
        activeGattPeerCount: Int = 0,
        isBleAdvertisingActive: Boolean = false,
        lastRfcommError: String? = null,
        lastBleError: String? = null,
        lastGattError: String? = null,
    ): LocalBluetoothHardwareProfile
}

/**
 * Production Android inspector querying [PackageManager], [BluetoothManager], and [BluetoothAdapter]
 * across Android 12–17+ (API 31–36+).
 */
class AndroidBluetoothHardwareInspector(
    context: Context,
    private val permissionChecker: BluetoothPermissionChecker = BluetoothPermissionChecker(context),
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BluetoothHardwareInspector {

    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager
    private val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    @SuppressLint("MissingPermission")
    override fun inspect(
        activeRfcommPeerCount: Int,
        activeGattPeerCount: Int,
        isBleAdvertisingActive: Boolean,
        lastRfcommError: String?,
        lastBleError: String?,
        lastGattError: String?,
    ): LocalBluetoothHardwareProfile {
        val hasClassicFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH) && adapter != null
        val hasBleFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && adapter != null
        val adapterState = readAdapterState()
        val radioOn = adapterState == AdapterRadioState.ON

        val hasConnect = permissionChecker.hasConnectPermission()
        val hasScan = permissionChecker.hasScanPermission()
        val hasAdvertise = permissionChecker.hasAdvertisePermission()

        val multiAdvSupported = hasBleFeature && radioOn && runCatching {
            adapter?.isMultipleAdvertisementSupported == true
        }.getOrDefault(false)

        val extendedAdvSupported = hasBleFeature && radioOn && runCatching {
            adapter?.isLeExtendedAdvertisingSupported == true
        }.getOrDefault(false)

        val le2mSupported = hasBleFeature && radioOn && runCatching {
            adapter?.isLe2MPhySupported == true
        }.getOrDefault(false)

        val leCodedSupported = hasBleFeature && radioOn && runCatching {
            adapter?.isLeCodedPhySupported == true
        }.getOrDefault(false)

        val leAudioSupported = if (hasBleFeature && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                adapter?.isLeAudioSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
            }.getOrDefault(false)
        } else {
            false
        }

        val a2dpConnected = hasClassicFeature && radioOn && hasConnect && runCatching {
            adapter?.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)

        val hfpConnected = hasClassicFeature && radioOn && hasConnect && runCatching {
            adapter?.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)

        val leAudioConnected = if (leAudioSupported && radioOn && hasConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                adapter?.getProfileConnectionState(BluetoothProfile.LE_AUDIO) == BluetoothProfile.STATE_CONNECTED
            }.getOrDefault(false)
        } else {
            false
        }

        val techMap = linkedMapOf<BluetoothTechnology, TechnologyDetail>()

        // 1. Classic BR/EDR
        techMap[BluetoothTechnology.CLASSIC_BR_EDR] = when {
            !hasClassicFeature -> TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.UNSUPPORTED,
                "Radio Bluetooth Classic absente sur cet appareil",
                "Couche radio principale BR/EDR",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise",
                "Couche radio principale BR/EDR",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.DISABLED,
                "Bluetooth désactivé dans les paramètres Android",
                "Couche radio principale BR/EDR",
            )
            activeRfcommPeerCount > 0 -> TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.CONNECTED,
                "$activeRfcommPeerCount lien(s) Classic actif(s)",
                "Couche radio principale BR/EDR",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.AVAILABLE,
                "Radio BR/EDR prête",
                "Couche radio principale BR/EDR",
            )
        }

        // 2. RFCOMM
        techMap[BluetoothTechnology.RFCOMM] = when {
            !hasClassicFeature -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.UNSUPPORTED,
                "Sockets RFCOMM indisponibles",
                "Transport principal voix Opus + Mesh E2EE",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise",
                "Transport principal voix Opus + Mesh E2EE",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Transport principal voix Opus + Mesh E2EE",
            )
            lastRfcommError != null && activeRfcommPeerCount == 0 -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.ERROR,
                lastRfcommError,
                "Transport principal voix Opus + Mesh E2EE",
            )
            activeRfcommPeerCount > 0 -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.CONNECTED,
                "$activeRfcommPeerCount session(s) RFCOMM confirmée(s)",
                "Transport principal voix Opus + Mesh E2EE",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.AVAILABLE,
                "Serveur/Client RFCOMM prêt (UUID DialMesh)",
                "Transport principal voix Opus + Mesh E2EE",
            )
        }

        // 3. BLE
        techMap[BluetoothTechnology.BLE] = when {
            !hasBleFeature -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.UNSUPPORTED,
                "Bluetooth Low Energy non pris en charge par le matériel",
                "Découverte basse consommation et signalisation",
            )
            !hasScan && !hasConnect -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.PERMISSION_MISSING,
                "Permissions BLUETOOTH_SCAN / CONNECT requises",
                "Découverte basse consommation et signalisation",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Découverte basse consommation et signalisation",
            )
            lastBleError != null -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.ERROR,
                lastBleError,
                "Découverte basse consommation et signalisation",
            )
            activeGattPeerCount > 0 -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.CONNECTED,
                "$activeGattPeerCount lien(s) BLE signalisation actif(s)",
                "Découverte basse consommation et signalisation",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.BLE,
                TechnologyStatus.AVAILABLE,
                buildString {
                    append("BLE prêt")
                    if (le2mSupported) append(" • 2M PHY")
                    if (leCodedSupported) append(" • Coded PHY")
                },
                "Découverte basse consommation et signalisation",
            )
        }

        // 4. GATT Client
        techMap[BluetoothTechnology.GATT_CLIENT] = when {
            !hasBleFeature -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.UNSUPPORTED,
                "GATT Client indisponible sans BLE",
                "Lecture capacités & signalisation sortante",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise",
                "Lecture capacités & signalisation sortante",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Lecture capacités & signalisation sortante",
            )
            lastGattError != null && activeGattPeerCount == 0 -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.ERROR,
                lastGattError,
                "Lecture capacités & signalisation sortante",
            )
            activeGattPeerCount > 0 -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.CONNECTED,
                "$activeGattPeerCount session(s) GATT (signalisation uniquement)",
                "Lecture capacités & signalisation sortante",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.AVAILABLE,
                "Client GATT DialMesh prêt",
                "Lecture capacités & signalisation sortante",
            )
        }

        // 5. GATT Server
        techMap[BluetoothTechnology.GATT_SERVER] = when {
            !hasBleFeature -> TechnologyDetail(
                BluetoothTechnology.GATT_SERVER,
                TechnologyStatus.UNSUPPORTED,
                "GATT Server indisponible sans BLE",
                "Service GATT DialMesh (Identité, Capacités, Statut)",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.GATT_SERVER,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise",
                "Service GATT DialMesh (Identité, Capacités, Statut)",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.GATT_SERVER,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Service GATT DialMesh (Identité, Capacités, Statut)",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.GATT_SERVER,
                TechnologyStatus.AVAILABLE,
                "Service GATT DialMesh prêt (4 caractéristiques)",
                "Service GATT DialMesh (Identité, Capacités, Statut)",
            )
        }

        // 6. BLE Advertising & Scanning
        techMap[BluetoothTechnology.BLE_ADVERTISING] = when {
            !hasBleFeature -> TechnologyDetail(
                BluetoothTechnology.BLE_ADVERTISING,
                TechnologyStatus.UNSUPPORTED,
                "Advertising BLE non supporté",
                "Annonce publique non sensible & scan DialMesh",
            )
            !hasAdvertise || !hasScan -> TechnologyDetail(
                BluetoothTechnology.BLE_ADVERTISING,
                TechnologyStatus.PERMISSION_MISSING,
                "Permissions BLUETOOTH_SCAN et BLUETOOTH_ADVERTISE requises",
                "Annonce publique non sensible & scan DialMesh",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.BLE_ADVERTISING,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Annonce publique non sensible & scan DialMesh",
            )
            !multiAdvSupported -> TechnologyDetail(
                BluetoothTechnology.BLE_ADVERTISING,
                TechnologyStatus.UNSUPPORTED,
                "Publicité BLE périphérique non supportée par ce chipset (scan seul possible)",
                "Annonce publique non sensible & scan DialMesh",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.BLE_ADVERTISING,
                TechnologyStatus.AVAILABLE,
                if (isBleAdvertisingActive) {
                    "Annonce BLE active (8 octets non sensibles)"
                } else {
                    if (extendedAdvSupported) "BLE Advertising + Extended prêts" else "BLE Advertising prêt"
                },
                "Annonce publique non sensible & scan DialMesh",
            )
        }

        // 7. Bluetooth Mesh standard (SIG) — strictly honest: never pretend proprietary routing is SIG Mesh
        techMap[BluetoothTechnology.BLUETOOTH_MESH] = TechnologyDetail(
            BluetoothTechnology.BLUETOOTH_MESH,
            TechnologyStatus.UNSUPPORTED,
            "Pile standard Bluetooth Mesh SIG non embarquée (inadaptée au flux vocal ; routage Mesh applicatif E2EE actif sur RFCOMM)",
            "Standard SIG réservé au contrôle / signalisation",
        )

        // 8. A2DP (Audio peripheral profile — distinct from DialMesh transport)
        techMap[BluetoothTechnology.A2DP] = when {
            !hasClassicFeature -> TechnologyDetail(
                BluetoothTechnology.A2DP,
                TechnologyStatus.UNSUPPORTED,
                "Profil A2DP indisponible",
                "Périphérique audio Bluetooth (sortie média)",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.A2DP,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise pour inspecter l'état A2DP",
                "Périphérique audio Bluetooth (sortie média)",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.A2DP,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Périphérique audio Bluetooth (sortie média)",
            )
            a2dpConnected -> TechnologyDetail(
                BluetoothTechnology.A2DP,
                TechnologyStatus.CONNECTED,
                "Périphérique audio A2DP connecté (distinct du transport RFCOMM)",
                "Périphérique audio Bluetooth (sortie média)",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.A2DP,
                TechnologyStatus.AVAILABLE,
                "Profil A2DP pris en charge (aucun casque connecté)",
                "Périphérique audio Bluetooth (sortie média)",
            )
        }

        // 9. HFP / HSP (Hands-Free voice peripheral profile)
        techMap[BluetoothTechnology.HFP] = when {
            !hasClassicFeature -> TechnologyDetail(
                BluetoothTechnology.HFP,
                TechnologyStatus.UNSUPPORTED,
                "Profil HFP indisponible",
                "Périphérique audio mains libres (micro + écouteur)",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.HFP,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise pour inspecter l'état HFP",
                "Périphérique audio mains libres (micro + écouteur)",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.HFP,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Périphérique audio mains libres (micro + écouteur)",
            )
            hfpConnected -> TechnologyDetail(
                BluetoothTechnology.HFP,
                TechnologyStatus.CONNECTED,
                "Casque mains libres HFP connecté",
                "Périphérique audio mains libres (micro + écouteur)",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.HFP,
                TechnologyStatus.AVAILABLE,
                "Profil HFP pris en charge (aucun casque connecté)",
                "Périphérique audio mains libres (micro + écouteur)",
            )
        }

        // 10. LE Audio (LC3) — API 33+ genuine hardware check only
        techMap[BluetoothTechnology.LE_AUDIO] = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.UNSUPPORTED,
                "Nécessite Android 13+ (API 33) — appareil sous API ${Build.VERSION.SDK_INT}",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
            !leAudioSupported -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.UNSUPPORTED,
                "Non pris en charge par le matériel / firmware Bluetooth de cet appareil",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
            !hasConnect -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.PERMISSION_MISSING,
                "Permission BLUETOOTH_CONNECT requise",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
            !radioOn -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.DISABLED,
                "Radio Bluetooth éteinte",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
            leAudioConnected -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.CONNECTED,
                "Périphérique LE Audio (LC3) connecté",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
            else -> TechnologyDetail(
                BluetoothTechnology.LE_AUDIO,
                TechnologyStatus.AVAILABLE,
                "Matériel compatible LE Audio / LC3 (aucun périphérique connecté)",
                "Audio Bluetooth nouvelle génération (codec LC3)",
            )
        }

        return LocalBluetoothHardwareProfile(
            deviceManufacturer = Build.MANUFACTURER.orEmpty(),
            deviceModel = Build.MODEL.orEmpty(),
            androidVersionRelease = Build.VERSION.RELEASE.orEmpty(),
            androidSdkInt = Build.VERSION.SDK_INT,
            adapterState = adapterState,
            technologies = techMap,
            isClassicSupported = hasClassicFeature,
            isBleSupported = hasBleFeature,
            isMultipleAdvertisementSupported = multiAdvSupported,
            isExtendedAdvertisingSupported = extendedAdvSupported,
            isLe2MPhySupported = le2mSupported,
            isLeCodedPhySupported = leCodedSupported,
            isLeAudioSupported = leAudioSupported,
            isLc3Available = leAudioSupported,
            isA2dpConnected = a2dpConnected,
            isHfpConnected = hfpConnected,
            isLeAudioConnected = leAudioConnected,
            inspectedAtMs = clockMs(),
        )
    }

    private fun readAdapterState(): AdapterRadioState {
        val current = adapter ?: return AdapterRadioState.UNAVAILABLE
        return when (current.state) {
            BluetoothAdapter.STATE_ON -> AdapterRadioState.ON
            BluetoothAdapter.STATE_TURNING_ON -> AdapterRadioState.TURNING_ON
            BluetoothAdapter.STATE_TURNING_OFF -> AdapterRadioState.TURNING_OFF
            else -> AdapterRadioState.OFF
        }
    }
}

/**
 * Deterministic inspector for JVM unit tests (e.g. simulating Galaxy S25 Dual-Mode+LE Audio vs
 * Classic-only or BLE-only devices).
 */
class StaticBluetoothHardwareInspector(
    var profile: LocalBluetoothHardwareProfile,
) : BluetoothHardwareInspector {
    override fun inspect(
        activeRfcommPeerCount: Int,
        activeGattPeerCount: Int,
        isBleAdvertisingActive: Boolean,
        lastRfcommError: String?,
        lastBleError: String?,
        lastGattError: String?,
    ): LocalBluetoothHardwareProfile {
        val updated = profile.technologies.toMutableMap()
        if (activeRfcommPeerCount > 0 && profile.isClassicSupported) {
            updated[BluetoothTechnology.RFCOMM] = TechnologyDetail(
                BluetoothTechnology.RFCOMM,
                TechnologyStatus.CONNECTED,
                "$activeRfcommPeerCount session(s) RFCOMM active(s)",
                "Transport principal voix Opus + Mesh E2EE",
            )
            updated[BluetoothTechnology.CLASSIC_BR_EDR] = TechnologyDetail(
                BluetoothTechnology.CLASSIC_BR_EDR,
                TechnologyStatus.CONNECTED,
                "$activeRfcommPeerCount lien(s) Classic actif(s)",
                "Couche radio principale BR/EDR",
            )
        }
        if (activeGattPeerCount > 0 && profile.isBleSupported) {
            updated[BluetoothTechnology.GATT_CLIENT] = TechnologyDetail(
                BluetoothTechnology.GATT_CLIENT,
                TechnologyStatus.CONNECTED,
                "$activeGattPeerCount session(s) GATT (signalisation uniquement)",
                "Lecture capacités & signalisation sortante",
            )
        }
        return profile.copy(technologies = updated)
    }
}
