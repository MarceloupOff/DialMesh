package com.dialmesh.protocol

data class PacketDedupKey(
    val origin: NodeId,
    val type: PacketType,
    val sequenceNumber: Long,
)

/**
 * Thread-safe bounded LRU + TTL packet deduplication cache preventing multi-hop broadcast/relay storms
 * and duplicate control processing.
 */
class DeduplicationCache(
    val maxSize: Int = 2048,
    val ttlMs: Long = 30_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxSize in 16..65_536) { "maxSize must be in 16..65536" }
        require(ttlMs > 0L) { "ttlMs must be positive" }
    }

    private val lock = Any()
    private val entries = object : LinkedHashMap<PacketDedupKey, Long>(minOf(maxSize, 256), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PacketDedupKey, Long>?): Boolean =
            size > maxSize
    }

    /**
     * Returns `true` if [packet] has NOT been seen within [ttlMs] and records it;
     * returns `false` if it is a duplicate.
     */
    fun markSeenIfNew(packet: WirePacket): Boolean = markSeenIfNew(
        origin = packet.header.origin,
        type = packet.header.type,
        sequenceNumber = packet.header.sequenceNumber,
    )

    fun markSeenIfNew(origin: NodeId, type: PacketType, sequenceNumber: Long): Boolean {
        val now = clockMs()
        val key = PacketDedupKey(origin, type, sequenceNumber)
        synchronized(lock) {
            val prevSeenAt = entries[key]
            if (prevSeenAt != null && (now - prevSeenAt) < ttlMs) {
                return false
            }
            entries[key] = now
            return true
        }
    }

    fun contains(origin: NodeId, type: PacketType, sequenceNumber: Long): Boolean {
        val now = clockMs()
        val key = PacketDedupKey(origin, type, sequenceNumber)
        synchronized(lock) {
            val prevSeenAt = entries[key] ?: return false
            if ((now - prevSeenAt) >= ttlMs) {
                entries.remove(key)
                return false
            }
            return true
        }
    }

    fun pruneExpired(): Int {
        val now = clockMs()
        var removed = 0
        synchronized(lock) {
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if ((now - entry.value) >= ttlMs) {
                    iter.remove()
                    removed++
                }
            }
        }
        return removed
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}

/**
 * Enforces hop limits, relayable packet-type whitelisting, and origin self-loop rejection
 * when forwarding packets across intermediate relays.
 */
object HopGuard {

    /**
     * Decrements [packet]'s TTL and marks [PacketFlags.RELAYED], returning a fresh CRC-valid [WirePacket],
     * or returns `null` if:
     * - the packet type is non-relayable (`!packet.header.type.isRelayable`),
     * - `packet.header.ttl <= 1` (`ttl - 1 <= 0`, hop budget exhausted),
     * - `localNodeId != null` and `packet.header.origin == localNodeId` (self-originated loop!).
     */
    fun decrementOrDrop(packet: WirePacket, localNodeId: NodeId? = null): WirePacket? {
        if (!packet.header.type.isRelayable) {
            return null
        }
        if (localNodeId != null && packet.header.origin == localNodeId) {
            return null
        }
        val nextTtl = packet.header.ttl - 1
        if (nextTtl <= 0 || nextTtl > ProtocolConstants.MAX_TTL_HOPS) {
            return null
        }
        return packet.withRelayedHop(nextTtl)
    }

    /**
     * Validates a path vector `visitedNodes` for loop-free route discovery/advertisements:
     * returns `true` iff [localNodeId] is NOT in [visitedNodes], [visitedNodes] contains no duplicates,
     * and `visitedNodes.size < maxHops`.
     */
    fun isLoopFreePath(
        visitedNodes: List<NodeId>,
        localNodeId: NodeId,
        maxHops: Int = ProtocolConstants.MAX_TTL_HOPS,
    ): Boolean {
        if (visitedNodes.size >= maxHops) return false
        if (visitedNodes.contains(localNodeId)) return false
        return visitedNodes.distinct().size == visitedNodes.size
    }
}
