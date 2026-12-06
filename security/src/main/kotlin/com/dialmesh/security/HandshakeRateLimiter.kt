package com.dialmesh.security

/**
 * Resource & DoS protection for cryptographic handshakes (`HandshakeRateLimiter`).
 *
 * Protects CPU (Ed25519 signature checks + X25519 scalar multiplications) and heap memory
 * against broken or malicious peers flooding `HANDSHAKE_INIT` packets over RFCOMM or relays:
 * - Enforces `maxPendingHandshakes` global cap on concurrent half-open sessions.
 * - Enforces `perPeerCooldownMs` minimum interval between handshake attempts from the same peer.
 * - Enforces `maxAttemptsPerWindow` sliding burst limit per peer.
 * - Automatically purges expired half-open handshakes older than `halfOpenTimeoutMs`.
 */
class HandshakeRateLimiter(
    val maxPendingHandshakes: Int = DEFAULT_MAX_PENDING_HANDSHAKES,
    val perPeerCooldownMs: Long = DEFAULT_PER_PEER_COOLDOWN_MS,
    val halfOpenTimeoutMs: Long = DEFAULT_HALF_OPEN_TIMEOUT_MS,
    val maxAttemptsPerMinutePerPeer: Int = DEFAULT_MAX_ATTEMPTS_PER_MINUTE,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(maxPendingHandshakes > 0) { "maxPendingHandshakes must be > 0" }
        require(perPeerCooldownMs >= 0L) { "perPeerCooldownMs must be >= 0" }
        require(halfOpenTimeoutMs > 0L) { "halfOpenTimeoutMs must be > 0" }
        require(maxAttemptsPerMinutePerPeer > 0) { "maxAttemptsPerMinutePerPeer must be > 0" }
    }

    private data class HalfOpenEntry(
        val sessionIdHex: String,
        val peerKey: String,
        val createdAtMs: Long,
        val onExpireCleanup: (() -> Unit)?,
    )

    private data class PeerAttemptHistory(
        var lastAttemptAtMs: Long,
        val recentTimestampsMs: ArrayDeque<Long> = ArrayDeque(),
    )

    private val lock = Any()
    private val pendingSessions = LinkedHashMap<String, HalfOpenEntry>()
    private val peerHistories = LinkedHashMap<String, PeerAttemptHistory>()

    val activePendingCount: Int
        get() = synchronized(lock) {
            evictExpiredLocked(clockMs())
            pendingSessions.size
        }

    /**
     * Checks whether a new handshake attempt with [peerIdentifier] (e.g. `nodeIdHex`) for [sessionIdHex]
     * is permitted right now, and registers it as a tracked half-open handshake if allowed.
     */
    fun tryAcquireHandshakeSlot(
        peerIdentifier: String,
        sessionIdHex: String,
        enforceCooldown: Boolean = true,
        onExpireCleanup: (() -> Unit)? = null,
    ): RateLimitDecision = synchronized(lock) {
        val now = clockMs()
        evictExpiredLocked(now)

        val normalizedPeer = peerIdentifier.lowercase()
        val normalizedSession = sessionIdHex.lowercase()

        if (pendingSessions.containsKey(normalizedSession)) {
            return RateLimitDecision.RejectedDuplicateSession(sessionIdHex)
        }

        if (enforceCooldown) {
            val history = peerHistories[normalizedPeer]
            if (history != null) {
                val elapsedSinceLast = now - history.lastAttemptAtMs
                if (perPeerCooldownMs > 0L && elapsedSinceLast < perPeerCooldownMs) {
                    return RateLimitDecision.RejectedPeerCooldown(
                        peerIdentifier = peerIdentifier,
                        retryAfterMs = perPeerCooldownMs - elapsedSinceLast,
                    )
                }
                while (history.recentTimestampsMs.isNotEmpty() &&
                    now - history.recentTimestampsMs.first() >= BURST_WINDOW_MS
                ) {
                    history.recentTimestampsMs.removeFirst()
                }
                if (history.recentTimestampsMs.size >= maxAttemptsPerMinutePerPeer) {
                    val oldest = history.recentTimestampsMs.first()
                    return RateLimitDecision.RejectedPeerBurstLimit(
                        peerIdentifier = peerIdentifier,
                        retryAfterMs = (BURST_WINDOW_MS - (now - oldest)).coerceAtLeast(1L),
                    )
                }
            }
        }

        if (pendingSessions.size >= maxPendingHandshakes) {
            return RateLimitDecision.RejectedMaxPendingReached(maxPendingHandshakes)
        }

        // Record attempt history (bounded map size to avoid memory exhaustion from random spoofed IDs)
        val history = peerHistories.getOrPut(normalizedPeer) { PeerAttemptHistory(now) }
        history.lastAttemptAtMs = now
        history.recentTimestampsMs.addLast(now)
        if (peerHistories.size > MAX_TRACKED_PEERS) {
            val eldestKey = peerHistories.keys.first()
            if (eldestKey != normalizedPeer) {
                peerHistories.remove(eldestKey)
            }
        }

        pendingSessions[normalizedSession] = HalfOpenEntry(
            sessionIdHex = normalizedSession,
            peerKey = normalizedPeer,
            createdAtMs = now,
            onExpireCleanup = onExpireCleanup,
        )
        RateLimitDecision.Allowed
    }

    /** Marks a half-open session as completed or aborted, freeing its pending slot immediately. */
    fun releaseHandshakeSlot(sessionIdHex: String): Boolean = synchronized(lock) {
        pendingSessions.remove(sessionIdHex.lowercase()) != null
    }

    /** Purges all half-open handshakes older than [halfOpenTimeoutMs] and returns how many expired. */
    fun evictExpired(): Int = synchronized(lock) {
        evictExpiredLocked(clockMs())
    }

    private fun evictExpiredLocked(nowMs: Long): Int {
        var removed = 0
        val iterator = pendingSessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (nowMs - entry.createdAtMs >= halfOpenTimeoutMs) {
                iterator.remove()
                entry.onExpireCleanup?.invoke()
                removed++
            }
        }
        // Also prune stale peer attempt histories older than BURST_WINDOW_MS
        val peerIter = peerHistories.entries.iterator()
        while (peerIter.hasNext()) {
            val h = peerIter.next().value
            if (nowMs - h.lastAttemptAtMs >= BURST_WINDOW_MS) {
                peerIter.remove()
            }
        }
        return removed
    }

    companion object {
        const val DEFAULT_MAX_PENDING_HANDSHAKES = 16
        const val DEFAULT_PER_PEER_COOLDOWN_MS = 500L
        const val DEFAULT_HALF_OPEN_TIMEOUT_MS = 15_000L
        const val DEFAULT_MAX_ATTEMPTS_PER_MINUTE = 12
        private const val BURST_WINDOW_MS = 60_000L
        private const val MAX_TRACKED_PEERS = 256
    }
}

sealed interface RateLimitDecision {
    data object Allowed : RateLimitDecision
    data class RejectedMaxPendingReached(val maxPending: Int) : RateLimitDecision
    data class RejectedDuplicateSession(val sessionIdHex: String) : RateLimitDecision
    data class RejectedPeerCooldown(val peerIdentifier: String, val retryAfterMs: Long) : RateLimitDecision
    data class RejectedPeerBurstLimit(val peerIdentifier: String, val retryAfterMs: Long) : RateLimitDecision
}
