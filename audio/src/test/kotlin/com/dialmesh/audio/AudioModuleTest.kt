package com.dialmesh.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

class AudioModuleTest {

    @Test
    fun audioLevelMeterMeasuresSilenceSpeechAndMutedFramesWithoutRetainingSamples() {
        val silence = ShortArray(320)
        val silentSnap = AudioLevelMeter.measure(silence)
        assertEquals(AudioLevelSnapshot.MIN_DBFS, silentSnap.dbfs, 0.01f)
        assertFalse(silentSnap.isSpeechLikely)

        val tone = ShortArray(320) { i ->
            (sin(2.0 * PI * 440.0 * i / 16_000.0) * 16_384.0).toInt().toShort()
        }
        val toneSnap = AudioLevelMeter.measure(tone)
        assertTrue("Expected speech-level dBFS (${toneSnap.dbfs})", toneSnap.dbfs in -12.0f..-6.0f)
        assertTrue(toneSnap.isSpeechLikely)

        val mutedSnap = AudioLevelMeter.measure(tone, isMuted = true)
        assertTrue(mutedSnap.isMuted)
        assertEquals(AudioLevelSnapshot.MIN_DBFS, mutedSnap.dbfs, 0.01f)
    }

    @Test
    fun audioSessionManagerHandlesFocusRoutingHotplugDuckingAndInterruptions() {
        val fakePlatform = FakeAudioPlatformAdapter()
        val sessionManager = AudioSessionManager(
            platform = fakePlatform,
            allowBluetoothAudioRouting = false,
        )

        var lastDuckGain = 1.0f
        var interruptedCount = 0
        var resumedCount = 0
        sessionManager.addListener(object : AudioInterruptionListener {
            override fun onInterruptionStarted(transient: Boolean) {
                interruptedCount++
            }

            override fun onInterruptionEnded() {
                resumedCount++
            }

            override fun onDuckingChanged(gainMultiplier: Float) {
                lastDuckGain = gainMultiplier
            }
        })

        // Default endpoints: Earpiece (1), Speakerphone (2), Bluetooth Headset (3 - ignored when allowBluetooth=false)
        fakePlatform.endpoints = mutableListOf(
            AudioDeviceEndpoint(1, AudioRouteType.EARPIECE, "Built-in Earpiece"),
            AudioDeviceEndpoint(2, AudioRouteType.SPEAKERPHONE, "Built-in Speaker"),
            AudioDeviceEndpoint(3, AudioRouteType.BLUETOOTH_HEADSET, "BT Headset"),
        )

        assertTrue(sessionManager.acquireCallSession(preferSpeakerphone = false))
        assertTrue(fakePlatform.inCommunicationMode)
        assertEquals(AudioRouteType.EARPIECE, sessionManager.state.value.activeRoute)
        assertFalse("BT route should be excluded to protect RFCOMM mesh airtime", sessionManager.state.value.availableRoutes.contains(AudioRouteType.BLUETOOTH_HEADSET))

        // Toggle speakerphone ON
        sessionManager.setSpeakerphoneEnabled(true)
        assertEquals(AudioRouteType.SPEAKERPHONE, sessionManager.state.value.activeRoute)

        // Toggle speakerphone OFF -> back to Earpiece, then hot-plug a Wired Headset!
        sessionManager.setSpeakerphoneEnabled(false)
        assertEquals(AudioRouteType.EARPIECE, sessionManager.state.value.activeRoute)

        fakePlatform.endpoints.add(AudioDeviceEndpoint(4, AudioRouteType.WIRED_HEADSET, "3.5mm Headset"))
        fakePlatform.userPreferredClearedForAutoHotplugTest()
        // Re-evaluating hot-plug when user hasn't forced speakerphone: test fresh call with headset attached
        sessionManager.releaseCallSession()
        assertFalse(fakePlatform.inCommunicationMode)

        assertTrue(sessionManager.acquireCallSession(preferSpeakerphone = false))
        assertEquals("Wired headset should auto-select over earpiece", AudioRouteType.WIRED_HEADSET, sessionManager.state.value.activeRoute)

        // Unplug wired headset mid-call -> automatically falls back to Earpiece!
        fakePlatform.endpoints.removeAll { it.type == AudioRouteType.WIRED_HEADSET }
        fakePlatform.triggerHotplug()
        assertEquals(AudioRouteType.EARPIECE, sessionManager.state.value.activeRoute)

        // Simulate transient ducking -> gain drops to 0.25f
        fakePlatform.deliverFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(AudioSessionManager.DUCKING_GAIN, lastDuckGain, 0.001f)
        assertEquals(AudioFocusStatus.TRANSIENT_DUCKING, sessionManager.state.value.focusStatus)

        // Simulate transient focus loss (incoming PSTN call) -> pause interruption -> regain focus
        fakePlatform.deliverFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, interruptedCount)
        assertTrue(sessionManager.state.value.isInterrupted)

        fakePlatform.deliverFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, resumedCount)
        assertFalse(sessionManager.state.value.isInterrupted)
        assertEquals(1.0f, lastDuckGain, 0.001f)

        sessionManager.releaseCallSession()
        assertFalse(sessionManager.state.value.isSessionActive)
        assertTrue(fakePlatform.focusAbandoned)
    }

    @Test
    fun audioCaptureEngineNeverOpensMicBeforeStartAssemblesPartialReadsAndZeroesWhenMuted() {
        val micOpened = AtomicBoolean(false)
        val micClosed = AtomicBoolean(false)
        val framesLatch = CountDownLatch(4)
        val capturedFrames = CopyOnWriteArrayList<ShortArray>()

        val factory = PcmCaptureSessionFactory { rate, _ ->
            micOpened.set(true)
            object : PcmCaptureSession {
                override val negotiatedSampleRateHz: Int = rate
                override val effectsStatus = CaptureHardwareEffectsStatus(
                    acousticEchoCancelerActive = true,
                    noiseSuppressorActive = true,
                    automaticGainControlActive = false,
                )
                private var callIdx = 0

                override fun readSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                    if (micClosed.get()) return 0
                    // Deliberately return partial sub-frame chunks (e.g. 110 shorts at a time)
                    val chunk = minOf(length, 110)
                    for (i in 0 until chunk) {
                        buffer[offset + i] = 4_200
                    }
                    callIdx++
                    if (callIdx > 20) {
                        Thread.sleep(5L)
                    }
                    return chunk
                }

                override fun close() {
                    micClosed.set(true)
                }
            }
        }

        val engine = AudioCaptureEngine(factory)
        // Strict privacy invariant: instantiating AudioCaptureEngine NEVER opens microphone!
        assertFalse("Microphone must remain closed until startCapture()", micOpened.get())

        engine.startCapture(sampleRateHz = 16_000, frameDurationMs = 20) { frame ->
            capturedFrames.add(frame)
            framesLatch.countDown()
        }

        assertTrue(micOpened.get())
        assertTrue(engine.state.value.effectsStatus.acousticEchoCancelerActive)
        assertTrue(framesLatch.await(2, TimeUnit.SECONDS))
        assertTrue(capturedFrames.all { it.size == 320 })
        assertTrue(capturedFrames.first().all { it.toInt() == 4_200 })

        // Mute microphone -> subsequent frames must be 100% zeroed!
        engine.setMuted(true)
        val mutedLatch = CountDownLatch(2)
        val postMuteFrames = CopyOnWriteArrayList<ShortArray>()
        engine.stopCapture()
        assertTrue("stopCapture() must close hardware session immediately", micClosed.get())

        micClosed.set(false)
        engine.startCapture(sampleRateHz = 16_000, frameDurationMs = 20) { frame ->
            postMuteFrames.add(frame)
            mutedLatch.countDown()
        }
        assertTrue(mutedLatch.await(2, TimeUnit.SECONDS))
        assertTrue("Muted capture must emit pure zeroes", postMuteFrames.all { f -> f.all { it.toInt() == 0 } })
        assertTrue(engine.inputLevel.value.isMuted)

        engine.close()
        assertTrue(micClosed.get())
        assertFalse(engine.isCapturing)
    }

    @Test
    fun audioPlaybackEnginePullsFramesAppliesDuckingGainAndReleasesTrackCleanly() {
        val trackClosed = AtomicBoolean(false)
        val writtenFrames = CopyOnWriteArrayList<ShortArray>()
        val latch = CountDownLatch(3)

        val sinkFactory = PcmPlaybackSessionFactory { rate, _ ->
            object : PcmPlaybackSession {
                override val sampleRateHz: Int = rate
                override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                    if (trackClosed.get()) return 0
                    writtenFrames.add(buffer.copyOfRange(offset, offset + length))
                    latch.countDown()
                    Thread.sleep(5L)
                    return length
                }
                override fun pause() {}
                override fun resume() {}
                override fun close() {
                    trackClosed.set(true)
                }
            }
        }

        val playback = AudioPlaybackEngine(sinkFactory)
        playback.setGainMultiplier(0.5f)
        val pullCounter = AtomicInteger(0)

        playback.startPullPlayout(sampleRateHz = 16_000, frameDurationMs = 20) { outBuf ->
            pullCounter.incrementAndGet()
            outBuf.fill(8_000)
        }

        assertTrue(latch.await(2, TimeUnit.SECONDS))
        playback.stopPlayback()

        assertTrue(trackClosed.get())
        assertFalse(playback.isPlaying)
        assertTrue(pullCounter.get() >= 3)
        // With 0.5f ducking gain, 8000 PCM amplitude scales cleanly to 4000!
        assertEquals(4_000, writtenFrames.first()[0].toInt())
    }

    private class FakeAudioPlatformAdapter : AudioPlatformAdapter {
        var grantFocus: Boolean = true
        var focusAbandoned: Boolean = false
        var inCommunicationMode: Boolean = false
        var endpoints: MutableList<AudioDeviceEndpoint> = mutableListOf()
        var selectedEndpointId: Int? = null

        private var focusCallback: ((Int) -> Unit)? = null
        private var hotplugCallback: (() -> Unit)? = null

        override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Boolean {
            focusCallback = onFocusChange
            focusAbandoned = false
            return grantFocus
        }

        override fun abandonVoiceFocus() {
            focusAbandoned = true
        }

        override fun enterCommunicationMode() {
            inCommunicationMode = true
        }

        override fun exitCommunicationMode() {
            inCommunicationMode = false
        }

        override fun listAvailableEndpoints(): List<AudioDeviceEndpoint> = endpoints.toList()

        override fun selectCommunicationEndpoint(endpointId: Int): Boolean {
            selectedEndpointId = endpointId
            return endpoints.any { it.id == endpointId }
        }

        override fun clearCommunicationEndpoint() {
            selectedEndpointId = null
        }

        override fun registerDeviceHotplugListener(onDevicesUpdated: () -> Unit) {
            hotplugCallback = onDevicesUpdated
        }

        override fun unregisterDeviceHotplugListener() {
            hotplugCallback = null
        }

        fun deliverFocusChange(change: Int) {
            focusCallback?.invoke(change)
        }

        fun triggerHotplug() {
            hotplugCallback?.invoke()
        }

        fun userPreferredClearedForAutoHotplugTest() {}
    }
}
