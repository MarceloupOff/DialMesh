package com.dialmesh.bluetooth

import java.util.UUID

/**
 * Constants and defaults for DialMesh Bluetooth transports (Classic RFCOMM, BLE Advertising & GATT).
 *
 * Transport separation:
 * - Bluetooth Classic RFCOMM is the primary realtime voice & encrypted Mesh data transport.
 * - BLE Advertising & BLE GATT handle low-power DialMesh node discovery, capability exchange,
 *   and non-voice control signaling.
 * - Zero Wi-Fi, zero Internet, zero unverified BLE audio streaming.
 */
object BluetoothConstants {
    /**
     * Deterministic UUID for the DialMesh Classic RFCOMM service record in SDP (v1 & v2 compatible).
     */
    val SERVICE_UUID: UUID = UUID.fromString("8f54d1a1-6e58-4b92-9c56-5600d1a1be58")

    /**
     * Versioned DialMesh v2 BLE Discovery & GATT Control Service UUID.
     */
    val BLE_SERVICE_UUID: UUID = UUID.fromString("8f54d1a2-6e58-4b92-9c56-5600d1a1be58")

    /**
     * GATT Characteristic (READ): Public node identity metadata (version, short ID, display name).
     * Never exposes private keys or session secrets.
     */
    val GATT_CHAR_IDENTITY_UUID: UUID = UUID.fromString("8f54d1a3-6e58-4b92-9c56-5600d1a1be58")

    /**
     * GATT Characteristic (READ): Supported Bluetooth technologies bitmask and RFCOMM availability.
     */
    val GATT_CHAR_CAPABILITIES_UUID: UUID = UUID.fromString("8f54d1a4-6e58-4b92-9c56-5600d1a1be58")

    /**
     * GATT Characteristic (WRITE / NOTIFY): Non-voice control & presence signaling channel.
     */
    val GATT_CHAR_SIGNALING_UUID: UUID = UUID.fromString("8f54d1a5-6e58-4b92-9c56-5600d1a1be58")

    /**
     * GATT Characteristic (READ / NOTIFY): Relay availability and node status summary.
     */
    val GATT_CHAR_STATUS_UUID: UUID = UUID.fromString("8f54d1a6-6e58-4b92-9c56-5600d1a1be58")

    /**
     * Standard Bluetooth SIG Client Characteristic Configuration Descriptor (CCCD) UUID.
     */
    val GATT_CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /**
     * DialMesh BLE advertisement payload format version.
     */
    const val BLE_ADV_FORMAT_VERSION: Byte = 2

    /**
     * Bounded BLE scan duration (ms) and minimum interval between scans to limit battery drain.
     */
    const val DEFAULT_BLE_SCAN_DURATION_MS: Long = 10_000L
    const val MIN_BLE_SCAN_INTERVAL_MS: Long = 5_000L
    const val GATT_OPERATION_TIMEOUT_MS: Long = 8_000L

    /**
     * SDP service name registered when listening for incoming RFCOMM connections.
     */
    const val SDP_SERVICE_NAME: String = "DialMeshRFCOMM"

    /**
     * Conservative default piconet simultaneous RFCOMM link limit on Android phones.
     * Standard Bluetooth Classic radios reliably sustain 3–4 active links concurrently
     * while maintaining voice-grade throughput and latency.
     */
    const val DEFAULT_MAX_SIMULTANEOUS_CONNECTIONS: Int = 4

    /**
     * Bounded discovery duration (ms) to prevent battery drain and ACL contention.
     */
    const val DEFAULT_DISCOVERY_DURATION_MS: Long = 12_000L

    /**
     * Discoverable duration requested via ACTION_REQUEST_DISCOVERABLE (seconds).
     */
    const val DEFAULT_DISCOVERABLE_DURATION_SECONDS: Int = 120

    /**
     * Timeout waiting for an RFCOMM socket connect + HELLO handshake confirmation (ms).
     */
    const val HELLO_HANDSHAKE_TIMEOUT_MS: Long = 8_000L

    /**
     * Periodic PING interval for live RTT measurement (ms).
     */
    const val DEFAULT_PING_INTERVAL_MS: Long = 3_000L

    /**
     * Periodic KEEPALIVE interval when link is otherwise idle (ms).
     */
    const val DEFAULT_KEEPALIVE_INTERVAL_MS: Long = 5_000L

    /**
     * Dead-socket timeout if no frames (PING/PONG/KEEPALIVE/data) arrive from peer (ms).
     */
    const val DEFAULT_READ_INACTIVITY_TIMEOUT_MS: Long = 12_000L

    /**
     * Exponential backoff parameters for automatic peer reconnection.
     */
    const val INITIAL_RECONNECT_DELAY_MS: Long = 1_000L
    const val MAX_RECONNECT_DELAY_MS: Long = 30_000L
    const val DEFAULT_MAX_RECONNECT_ATTEMPTS: Int = 6
    const val RECONNECT_JITTER_RATIO: Double = 0.20
}
