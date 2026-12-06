package com.dialmesh.bluetooth

import java.util.UUID

/**
 * Constants and defaults for DialMesh Bluetooth Classic RFCOMM transport.
 *
 * DialMesh exclusively uses Bluetooth Classic RFCOMM (encrypted & authenticated SPP-style sockets).
 * Zero Wi-Fi, zero Internet, zero BLE audio.
 */
object BluetoothConstants {
    /**
     * Deterministic UUID for the DialMesh RFCOMM service record in SDP.
     */
    val SERVICE_UUID: UUID = UUID.fromString("8f54d1a1-6e58-4b92-9c56-5600d1a1be58")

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
