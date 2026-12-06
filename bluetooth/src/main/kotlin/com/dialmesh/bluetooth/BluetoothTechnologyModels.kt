package com.dialmesh.bluetooth

/**
 * Exhaustive list of Bluetooth technologies inspected, managed, or documented by DialMesh 2.0.
 */
enum class BluetoothTechnology(
    val displayName: String,
    val shortLabel: String,
    val category: String,
) {
    CLASSIC_BR_EDR("Bluetooth Classic (BR/EDR)", "Classic", "Transport principal"),
    RFCOMM("RFCOMM (SPP)", "RFCOMM", "Transport voix & Mesh"),
    BLE("Bluetooth Low Energy (BLE)", "BLE", "Découverte & contrôle"),
    GATT_CLIENT("BLE GATT Client", "GATT Client", "Signalisation"),
    GATT_SERVER("BLE GATT Server", "GATT Server", "Signalisation"),
    BLE_ADVERTISING("BLE Advertising & Scan", "BLE Adv", "Découverte"),
    BLUETOOTH_MESH("Bluetooth Mesh (SIG)", "BT Mesh", "Standard Mesh"),
    A2DP("Audio A2DP", "A2DP", "Périphérique audio"),
    HFP("Audio HFP / HSP", "HFP", "Périphérique audio"),
    LE_AUDIO("LE Audio (LC3)", "LE Audio", "Audio nouvelle génération"),
}

/**
 * Strict, honest operational status of each Bluetooth technology.
 * Never reports [CONNECTED] when a technology is merely [AVAILABLE].
 */
enum class TechnologyStatus(val frenchLabel: String) {
    AVAILABLE("Disponible"),
    UNSUPPORTED("Non pris en charge"),
    DISABLED("Désactivé"),
    PERMISSION_MISSING("Autorisation manquante"),
    ERROR("Erreur"),
    CONNECTED("Connecté"),
}

/**
 * Dual-mode classification of a remote Bluetooth peer.
 */
enum class BluetoothDeviceMode(val frenchLabel: String) {
    CLASSIC_ONLY("Classic uniquement"),
    BLE_ONLY("BLE uniquement"),
    DUAL_MODE("Dual Mode (Classic + BLE)"),
    UNKNOWN("Inconnu"),
}

/**
 * Compact bitmask advertised in non-sensitive BLE discovery packets and GATT Capabilities reads.
 */
object BluetoothCapabilityFlags {
    const val NONE: Int = 0
    const val CLASSIC_RFCOMM: Int = 1 shl 0
    const val BLE_ADVERTISING: Int = 1 shl 1
    const val BLE_GATT: Int = 1 shl 2
    const val RELAY_AVAILABLE: Int = 1 shl 3
    const val LE_AUDIO_SUPPORTED: Int = 1 shl 4

    fun has(mask: Int, flag: Int): Boolean = (mask and flag) != 0
}

/**
 * Non-sensitive 8-byte BLE Service Data payload advertised for DialMesh node discovery.
 *
 * Layout (8 bytes total — fits cleanly within legacy 31-byte BLE ADV PDU):
 * - Byte 0: formatVersion ([BluetoothConstants.BLE_ADV_FORMAT_VERSION])
 * - Byte 1: capabilityFlags ([BluetoothCapabilityFlags])
 * - Bytes 2..5: 4-byte public prefix of the node's SHA-256 NodeId (NEVER a private key!)
 * - Byte 6: upper nibble = active RFCOMM links (0..15), lower nibble = max RFCOMM links (0..15)
 * - Byte 7: reserved (0x00)
 */
data class BleAdvertisementPayload(
    val formatVersion: Byte = BluetoothConstants.BLE_ADV_FORMAT_VERSION,
    val capabilityFlags: Int,
    val nodeIdPrefixHex: String,
    val activeConnections: Int,
    val maxConnections: Int,
) {
    fun encode(): ByteArray {
        val out = ByteArray(ENCODED_SIZE_BYTES)
        out[0] = formatVersion
        out[1] = (capabilityFlags and 0xFF).toByte()
        val prefixBytes = hexToFourBytes(nodeIdPrefixHex)
        System.arraycopy(prefixBytes, 0, out, 2, 4)
        val activeNibble = activeConnections.coerceIn(0, 15)
        val maxNibble = maxConnections.coerceIn(0, 15)
        out[6] = ((activeNibble shl 4) or maxNibble).toByte()
        out[7] = 0
        return out
    }

    companion object {
        const val ENCODED_SIZE_BYTES: Int = 8

        fun decode(bytes: ByteArray): BleAdvertisementPayload? {
            if (bytes.size < ENCODED_SIZE_BYTES) return null
            val version = bytes[0]
            if (version <= 0) return null
            val flags = bytes[1].toInt() and 0xFF
            val prefixHex = buildString(8) {
                for (i in 2..5) {
                    append(((bytes[i].toInt() shr 4) and 0x0F).toString(16))
                    append((bytes[i].toInt() and 0x0F).toString(16))
                }
            }.lowercase()
            val connByte = bytes[6].toInt() and 0xFF
            val active = (connByte shr 4) and 0x0F
            val max = connByte and 0x0F
            return BleAdvertisementPayload(
                formatVersion = version,
                capabilityFlags = flags,
                nodeIdPrefixHex = prefixHex,
                activeConnections = active,
                maxConnections = max,
            )
        }

        private fun hexToFourBytes(hex: String): ByteArray {
            val clean = hex.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                .padEnd(8, '0')
                .take(8)
            return ByteArray(4) { idx ->
                clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        }
    }
}

/**
 * Capability matrix tracked per discovered or connected remote device.
 */
data class BluetoothDeviceCapabilities(
    val address: String,
    val name: String? = null,
    val nodeIdPrefixHex: String? = null,
    val deviceMode: BluetoothDeviceMode = BluetoothDeviceMode.UNKNOWN,
    val supportsClassicRfcomm: Boolean = false,
    val supportsBle: Boolean = false,
    val supportsGatt: Boolean = false,
    val supportsRelay: Boolean = false,
    val supportsLeAudio: Boolean = false,
    val isDialMeshNode: Boolean = false,
    val rssiDbm: Int? = null,
    val lastSeenMs: Long = 0L,
    val discoveredVia: Set<BluetoothTechnology> = emptySet(),
) {
    /**
     * True only when Bluetooth Classic RFCOMM is known to be supported by this device.
     * BLE-only devices CANNOT carry DialMesh realtime voice streams.
     */
    val isVoiceCapable: Boolean
        get() = supportsClassicRfcomm && deviceMode != BluetoothDeviceMode.BLE_ONLY

    fun mergeWith(other: BluetoothDeviceCapabilities): BluetoothDeviceCapabilities {
        val mergedClassic = supportsClassicRfcomm || other.supportsClassicRfcomm
        val mergedBle = supportsBle || other.supportsBle
        val mergedMode = when {
            mergedClassic && mergedBle -> BluetoothDeviceMode.DUAL_MODE
            mergedClassic -> BluetoothDeviceMode.CLASSIC_ONLY
            mergedBle -> BluetoothDeviceMode.BLE_ONLY
            other.deviceMode != BluetoothDeviceMode.UNKNOWN -> other.deviceMode
            else -> deviceMode
        }
        return copy(
            name = other.name?.takeIf { it.isNotBlank() } ?: name,
            nodeIdPrefixHex = other.nodeIdPrefixHex ?: nodeIdPrefixHex,
            deviceMode = mergedMode,
            supportsClassicRfcomm = mergedClassic,
            supportsBle = mergedBle,
            supportsGatt = supportsGatt || other.supportsGatt,
            supportsRelay = supportsRelay || other.supportsRelay,
            supportsLeAudio = supportsLeAudio || other.supportsLeAudio,
            isDialMeshNode = isDialMeshNode || other.isDialMeshNode,
            rssiDbm = other.rssiDbm ?: rssiDbm,
            lastSeenMs = maxOf(lastSeenMs, other.lastSeenMs),
            discoveredVia = discoveredVia + other.discoveredVia,
        )
    }
}

/**
 * Detailed status of one Bluetooth technology on the local Android device.
 */
data class TechnologyDetail(
    val technology: BluetoothTechnology,
    val status: TechnologyStatus,
    val detail: String,
    val roleDescription: String,
)

/**
 * Complete hardware & Android Bluetooth capability report for the local device.
 */
data class LocalBluetoothHardwareProfile(
    val deviceManufacturer: String = "",
    val deviceModel: String = "",
    val androidVersionRelease: String = "",
    val androidSdkInt: Int = 0,
    val adapterState: AdapterRadioState = AdapterRadioState.OFF,
    val technologies: Map<BluetoothTechnology, TechnologyDetail> = emptyMap(),
    val isClassicSupported: Boolean = false,
    val isBleSupported: Boolean = false,
    val isMultipleAdvertisementSupported: Boolean = false,
    val isExtendedAdvertisingSupported: Boolean = false,
    val isLe2MPhySupported: Boolean = false,
    val isLeCodedPhySupported: Boolean = false,
    val isLeAudioSupported: Boolean = false,
    val isLc3Available: Boolean = false,
    val isA2dpConnected: Boolean = false,
    val isHfpConnected: Boolean = false,
    val isLeAudioConnected: Boolean = false,
    val inspectedAtMs: Long = 0L,
) {
    fun statusOf(tech: BluetoothTechnology): TechnologyStatus =
        technologies[tech]?.status ?: TechnologyStatus.UNSUPPORTED

    fun localCapabilityBitmask(relayAvailable: Boolean): Int {
        var mask = BluetoothCapabilityFlags.NONE
        if (isClassicSupported) mask = mask or BluetoothCapabilityFlags.CLASSIC_RFCOMM
        if (isBleSupported && isMultipleAdvertisementSupported) {
            mask = mask or BluetoothCapabilityFlags.BLE_ADVERTISING
        }
        if (isBleSupported) mask = mask or BluetoothCapabilityFlags.BLE_GATT
        if (relayAvailable) mask = mask or BluetoothCapabilityFlags.RELAY_AVAILABLE
        if (isLeAudioSupported) mask = mask or BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED
        return mask
    }
}
