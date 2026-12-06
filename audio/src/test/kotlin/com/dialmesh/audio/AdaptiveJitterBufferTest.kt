package com.dialmesh.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveJitterBufferTest {

    @Test
    fun prebuffersToTargetDepthAndReordersOutOfOrderPackets() {
        var nowMs = 1_000L
        val jb = AdaptiveJitterBuffer(
            frameDurationMs = 20,
            minTargetDepthFrames = 2,
            maxTargetDepthFrames = 8,
            initialTargetDepthFrames = 3,
            clockMs = { nowMs },
        )

        // Push only 2 packets (out of order: seq 11 then seq 10) -> still pre-buffering (target = 3)
        assertTrue(jb.push(11L, byteArrayOf(11)))
        assertTrue(jb.pop() is JitterPopResult.Buffering)

        nowMs += 15L
        assertTrue(jb.push(10L, byteArrayOf(10)))
        val buffering = jb.pop() as JitterPopResult.Buffering
        assertEquals(2, buffering.bufferedFrames)
        assertEquals(3, buffering.targetFrames)

        // Push 3rd packet (seq 12) -> playout unlocks in exact sorted order 10, 11, 12!
        nowMs += 20L
        assertTrue(jb.push(12L, byteArrayOf(12)))

        val f10 = jb.pop() as JitterPopResult.Frame
        val f11 = jb.pop() as JitterPopResult.Frame
        val f12 = jb.pop() as JitterPopResult.Frame

        assertEquals(10L, f10.sequenceNumber)
        assertArrayEquals(byteArrayOf(10), f10.payload)
        assertEquals(11L, f11.sequenceNumber)
        assertEquals(12L, f12.sequenceNumber)
    }

    @Test
    fun rejectsDuplicatesAndLatePacketsAccurately() {
        val jb = AdaptiveJitterBuffer(initialTargetDepthFrames = 2)
        assertTrue(jb.push(1L, byteArrayOf(1), 100L))
        assertFalse("Duplicate while queued must be rejected", jb.push(1L, byteArrayOf(1), 105L))
        assertTrue(jb.push(2L, byteArrayOf(2), 120L))

        assertEquals(1L, (jb.pop() as JitterPopResult.Frame).sequenceNumber)
        assertEquals(2L, (jb.pop() as JitterPopResult.Frame).sequenceNumber)

        // Now nextExpectedSeq == 3 -> seq 1 and seq 2 arriving late must be dropped!
        assertFalse(jb.push(1L, byteArrayOf(1), 150L))
        assertFalse(jb.push(2L, byteArrayOf(2), 155L))

        val stats = jb.snapshotStats()
        assertEquals(1L, stats.duplicatePacketsDropped)
        assertEquals(2L, stats.latePacketsDropped)
    }

    @Test
    fun signalsNextFrameForFecWhenSinglePacketLostAndKeepsNextPacketForNormalDecode() {
        val jb = AdaptiveJitterBuffer(initialTargetDepthFrames = 2)
        jb.push(0L, byteArrayOf(10), 0L)
        jb.push(1L, byteArrayOf(11), 20L)

        assertEquals(0L, (jb.pop() as JitterPopResult.Frame).sequenceNumber)
        assertEquals(1L, (jb.pop() as JitterPopResult.Frame).sequenceNumber)

        // Packet 2 is lost, Packet 3 arrives carrying in-band LBRR FEC for Packet 2!
        jb.push(3L, byteArrayOf(33, 44), 60L)

        val fecPop = jb.pop() as JitterPopResult.NextFrameForFec
        assertEquals(2L, fecPop.missingSequenceNumber)
        assertEquals(3L, fecPop.nextSequenceNumber)
        assertArrayEquals(byteArrayOf(33, 44), fecPop.nextPacketPayload)

        // Next 20 ms tick pops Packet 3 itself for normal decoding!
        val normalPop = jb.pop() as JitterPopResult.Frame
        assertEquals(3L, normalPop.sequenceNumber)
        assertArrayEquals(byteArrayOf(33, 44), normalPop.payload)
        assertEquals(1L, jb.snapshotStats().fecRecoveriesSignaled)
    }

    @Test
    fun signalsPlcOnMultiPacketGapAndRebuffersCleanlyAfterSustainedStall() {
        val jb = AdaptiveJitterBuffer(
            initialTargetDepthFrames = 2,
            maxConsecutivePlcBeforeRebuffer = 3,
        )
        jb.push(0L, byteArrayOf(0), 0L)
        jb.push(1L, byteArrayOf(1), 20L)
        jb.pop()
        jb.pop()

        // Packets 2 & 3 lost; Packet 4 arrives -> seq 2 uses PLC, seq 3 uses FEC from seq 4, then Frame(4)
        jb.push(4L, byteArrayOf(4), 80L)
        assertEquals(2L, (jb.pop() as JitterPopResult.MissingFrameForPlc).missingSequenceNumber)
        val fecFor3 = jb.pop() as JitterPopResult.NextFrameForFec
        assertEquals(3L, fecFor3.missingSequenceNumber)
        assertEquals(4L, fecFor3.nextSequenceNumber)
        assertEquals(4L, (jb.pop() as JitterPopResult.Frame).sequenceNumber)

        // Now complete network stall -> 3 PLC frames followed by clean transition back to Buffering
        assertTrue(jb.pop() is JitterPopResult.MissingFrameForPlc)
        assertTrue(jb.pop() is JitterPopResult.MissingFrameForPlc)
        assertTrue(jb.pop() is JitterPopResult.MissingFrameForPlc)
        assertTrue(jb.pop() is JitterPopResult.Buffering)
    }

    @Test
    fun enforcesMaxCapacityBoundByEvictingOldestPacketsOnBurstOverflow() {
        val jb = AdaptiveJitterBuffer(
            initialTargetDepthFrames = 3,
            maxTargetDepthFrames = 8,
            maxCapacityFrames = 10,
        )
        for (seq in 0L until 18L) {
            jb.push(seq, byteArrayOf(seq.toByte()), seq * 20L)
        }

        assertEquals("Buffer must never exceed maxCapacityFrames", 10, jb.size)
        val stats = jb.snapshotStats()
        assertEquals(8L, stats.overflowPacketsDropped)

        // First popped frame should be seq 8 (oldest 0..7 were evicted to cap latency at 200 ms)
        val first = jb.pop() as JitterPopResult.Frame
        assertEquals(8L, first.sequenceNumber)
    }

    @Test
    fun adaptsTargetDepthUpwardUnderHighInterarrivalJitter() {
        val jb = AdaptiveJitterBuffer(
            frameDurationMs = 20,
            minTargetDepthFrames = 2,
            maxTargetDepthFrames = 8,
            initialTargetDepthFrames = 2,
        )

        // Simulate bursty Bluetooth RFCOMM jitter (alternating 0 ms bursts and 95 ms stalls)
        var arrival = 0L
        for (seq in 0L until 24L) {
            arrival += if (seq % 2L == 0L) 95L else 0L
            jb.push(seq, byteArrayOf(1), arrival)
        }

        assertTrue("Estimated jitter (${jb.estimatedJitterMs} ms) should rise", jb.estimatedJitterMs > 20.0)
        assertTrue(
            "Target depth (${jb.currentTargetDepthFrames} frames) should expand above initial 2",
            jb.currentTargetDepthFrames >= 4,
        )
    }
}
