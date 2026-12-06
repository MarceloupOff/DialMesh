package com.dialmesh.bluetooth

import com.dialmesh.diagnostics.InMemoryLogger
import com.dialmesh.protocol.NodeId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothMultiTechTest {

    @Test
    fun bleAdvertisementPayload_roundTripsCompactNonSensitive8Bytes() {
        val flags = BluetoothCapabilityFlags.CLASSIC_RFCOMM or
            BluetoothCapabilityFlags.BLE_GATT or
            BluetoothCapabilityFlags.RELAY_AVAILABLE
        val payload = BleAdvertisementPayload(
            capabilityFlags = flags,
            nodeIdPrefixHex = "a1b2c3d4",
            activeConnections = 2,
            maxConnections = 4,
        )
        val encoded = payload.encode()
        assertEquals(BleAdvertisementPayload.ENCODED_SIZE_BYTES, encoded.size)

        val decoded = BleAdvertisementPayload.decode(encoded)
        assertNotNull(decoded)
        assertEquals(BluetoothConstants.BLE_ADV_FORMAT_VERSION, decoded!!.formatVersion)
        assertEquals(flags, decoded.capabilityFlags)
        assertEquals("a1b2c3d4", decoded.nodeIdPrefixHex)
        assertEquals(2, decoded.activeConnections)
        assertEquals(4, decoded.maxConnections)
    }

    @Test
    fun deviceCapabilities_mergesClassicAndBleIntoDualMode() {
        val classicOnly = BluetoothDeviceCapabilities(
            address = "AA:BB:CC:DD:EE:01",
            name = "Galaxy S25",
            deviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
            supportsClassicRfcomm = true,
            discoveredVia = setOf(BluetoothTechnology.CLASSIC_BR_EDR),
        )
        val bleDiscovery = BluetoothDeviceCapabilities(
            address = "AA:BB:CC:DD:EE:01",
            nodeIdPrefixHex = "deadbeef",
            deviceMode = BluetoothDeviceMode.BLE_ONLY,
            supportsBle = true,
            supportsGatt = true,
            supportsRelay = true,
            isDialMeshNode = true,
            discoveredVia = setOf(BluetoothTechnology.BLE_ADVERTISING),
        )
        val merged = classicOnly.mergeWith(bleDiscovery)
        assertEquals(BluetoothDeviceMode.DUAL_MODE, merged.deviceMode)
        assertTrue(merged.supportsClassicRfcomm)
        assertTrue(merged.supportsBle)
        assertTrue(merged.supportsGatt)
        assertTrue(merged.supportsRelay)
        assertTrue(merged.isVoiceCapable)
        assertEquals("Galaxy S25", merged.name)
        assertEquals("deadbeef", merged.nodeIdPrefixHex)
        assertEquals(
            setOf(BluetoothTechnology.CLASSIC_BR_EDR, BluetoothTechnology.BLE_ADVERTISING),
            merged.discoveredVia,
        )
    }

    @Test
    fun transportManager_selectsRfcommForDualMode_andBlocksVoiceForBleOnlyPeer() {
        val network = SimulatedRfcommNetwork()
        val rawTransport = network.createTransport("00:11:22:33:44:01", "Galaxy S25")
        val connMgr = BluetoothConnectionManager(
            localNodeId = NodeId.random(),
            initialDisplayName = "Galaxy S25",
            transport = rawTransport,
        )
        val classicTransport = ClassicRfcommTransport(connMgr, rawTransport)
        val bleAdv = SimulatedBleAdvertisingTransport(supported = true)
        val bleGatt = SimulatedBleGattTransport(supported = true)
        val hwProfile = LocalBluetoothHardwareProfile(
            deviceManufacturer = "Samsung",
            deviceModel = "SM-S931B",
            androidVersionRelease = "17",
            androidSdkInt = 36,
            adapterState = AdapterRadioState.ON,
            isClassicSupported = true,
            isBleSupported = true,
            isMultipleAdvertisementSupported = true,
            isLeAudioSupported = true,
            isLc3Available = true,
            technologies = mapOf(
                BluetoothTechnology.CLASSIC_BR_EDR to TechnologyDetail(
                    BluetoothTechnology.CLASSIC_BR_EDR, TechnologyStatus.AVAILABLE, "Prêt", "BR/EDR",
                ),
                BluetoothTechnology.RFCOMM to TechnologyDetail(
                    BluetoothTechnology.RFCOMM, TechnologyStatus.AVAILABLE, "Prêt", "Voix",
                ),
                BluetoothTechnology.BLE to TechnologyDetail(
                    BluetoothTechnology.BLE, TechnologyStatus.AVAILABLE, "Prêt", "BLE",
                ),
                BluetoothTechnology.BLUETOOTH_MESH to TechnologyDetail(
                    BluetoothTechnology.BLUETOOTH_MESH, TechnologyStatus.UNSUPPORTED, "Non embarqué", "SIG Mesh",
                ),
            ),
        )
        var now = 10_000L
        val manager = BluetoothTransportManager(
            hardwareInspector = StaticBluetoothHardwareInspector(hwProfile),
            classicRfcommTransport = classicTransport,
            bleAdvertisingTransport = bleAdv,
            bleGattTransport = bleGatt,
            logger = InMemoryLogger(),
            clockMs = { now },
        )

        try {
            // Peer 1: Dual Mode (e.g., Redmi 13C advertising Classic + BLE GATT)
            manager.mergePeerCapability(
                BluetoothDeviceCapabilities(
                    address = "00:11:22:33:44:02",
                    name = "Redmi 13C",
                    deviceMode = BluetoothDeviceMode.DUAL_MODE,
                    supportsClassicRfcomm = true,
                    supportsBle = true,
                    supportsGatt = true,
                    isDialMeshNode = true,
                ),
            )
            val dualDecision = manager.selectTransportForPeer("00:11:22:33:44:02", requireVoice = true)
            assertTrue(dualDecision.isVoiceReady)
            assertEquals(BluetoothTechnology.RFCOMM, dualDecision.selectedVoiceTransport)
            assertEquals(BluetoothTechnology.GATT_CLIENT, dualDecision.selectedSignalingTransport)

            // Peer 2: BLE-only beacon/sensor — must NEVER be reported voice-ready!
            manager.mergePeerCapability(
                BluetoothDeviceCapabilities(
                    address = "00:11:22:33:44:03",
                    name = "BLE-Only-Node",
                    deviceMode = BluetoothDeviceMode.BLE_ONLY,
                    supportsClassicRfcomm = false,
                    supportsBle = true,
                    supportsGatt = true,
                ),
            )
            val bleOnlyDecision = manager.selectTransportForPeer("00:11:22:33:44:03", requireVoice = true)
            assertFalse(bleOnlyDecision.isVoiceReady)
            assertNull(bleOnlyDecision.selectedVoiceTransport)
            assertEquals(BluetoothTechnology.GATT_CLIENT, bleOnlyDecision.selectedSignalingTransport)

            // Connect GATT client only — activeVoiceLinkCount MUST remain 0!
            assertTrue(bleGatt.connectClient("00:11:22:33:44:03"))
            val snap = manager.refreshHardwareAndSnapshot()
            assertEquals(0, snap.activeVoiceLinkCount)
            assertEquals(1, snap.activeSignalingOnlyLinkCount)
            assertEquals(TechnologyStatus.AVAILABLE, snap.hardwareProfile.statusOf(BluetoothTechnology.RFCOMM))
            assertEquals(TechnologyStatus.CONNECTED, snap.hardwareProfile.statusOf(BluetoothTechnology.GATT_CLIENT))
            assertEquals(TechnologyStatus.UNSUPPORTED, snap.hardwareProfile.statusOf(BluetoothTechnology.BLUETOOTH_MESH))

            // Verify GATT signaling payload & capability mask roundtrip
            assertTrue(bleGatt.sendSignaling("00:11:22:33:44:03", "PING_SIG".toByteArray()))
            assertEquals(1, bleGatt.sentSignalingPayloads.size)
            val maskBytes = AndroidBleGattTransport.encodeCapabilityMask(
                BluetoothCapabilityFlags.CLASSIC_RFCOMM or BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED,
            )
            assertEquals(
                BluetoothCapabilityFlags.CLASSIC_RFCOMM or BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED,
                AndroidBleGattTransport.decodeCapabilityMask(maskBytes),
            )
        } finally {
            manager.close()
            connMgr.close()
        }
    }

    @Test
    fun transportManager_preservesActiveRfcommLinkWhenConnected() = runBlocking {
        val network = SimulatedRfcommNetwork()
        val transportA = network.createTransport("00:AA:00:00:00:01", "S25")
        val transportB = network.createTransport("00:AA:00:00:00:02", "Redmi13C")
        val mgrA = BluetoothConnectionManager(NodeId.random(), "S25", transportA)
        val mgrB = BluetoothConnectionManager(NodeId.random(), "Redmi13C", transportB)
        val classicA = ClassicRfcommTransport(mgrA, transportA)
        val hwProfile = LocalBluetoothHardwareProfile(
            adapterState = AdapterRadioState.ON,
            isClassicSupported = true,
            isBleSupported = true,
        )
        val transportManager = BluetoothTransportManager(
            hardwareInspector = StaticBluetoothHardwareInspector(hwProfile),
            classicRfcommTransport = classicA,
            bleAdvertisingTransport = SimulatedBleAdvertisingTransport(),
            bleGattTransport = SimulatedBleGattTransport(),
        )
        try {
            assertTrue(mgrB.startServer())
            val connectResult = mgrA.connectToAddress("00:AA:00:00:00:02", enableAutoReconnect = false)
            assertTrue(connectResult.isSuccess)
            val decision = transportManager.selectTransportForPeer("00:AA:00:00:00:02")
            assertTrue(decision.isVoiceReady)
            assertEquals(BluetoothTechnology.RFCOMM, decision.selectedVoiceTransport)
            assertTrue(decision.reason.contains("conservé", ignoreCase = true))
        } finally {
            transportManager.close()
            mgrA.close()
            mgrB.close()
        }
    }
}
