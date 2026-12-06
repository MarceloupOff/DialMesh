package com.dialmesh.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.dialmesh.app.di.DialMeshContainer
import com.dialmesh.app.diagnostics.DiagnosticTestStatus
import com.dialmesh.app.diagnostics.DiagnosticTestType
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.viewmodel.MainViewModel
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.call.DialMeshForegroundService
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AppModuleTest {

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun mergedAndroidManifestForbidsInternetAndLocationAndRegistersComponents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES,
        )

        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        // CRITICAL PRIVACY & OFFLINE GUARANTEES: ZERO Internet, ZERO GPS/Location
        assertFalse("INTERNET permission must NEVER be declared!", permissions.contains(Manifest.permission.INTERNET))
        assertFalse("ACCESS_FINE_LOCATION must NEVER be declared!", permissions.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertFalse("ACCESS_COARSE_LOCATION must NEVER be declared!", permissions.contains(Manifest.permission.ACCESS_COARSE_LOCATION))

        // Mandatory Bluetooth Classic + Audio + Foreground Service permissions
        assertTrue(permissions.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(permissions.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(permissions.contains(Manifest.permission.BLUETOOTH_ADVERTISE))
        assertTrue(permissions.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(permissions.contains(Manifest.permission.MODIFY_AUDIO_SETTINGS))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE_MICROPHONE))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE))
        assertTrue(permissions.contains(Manifest.permission.POST_NOTIFICATIONS))

        val serviceInfo = pm.getServiceInfo(ComponentName(context, DialMeshForegroundService::class.java), 0)
        assertNotNull(serviceInfo)
        assertFalse("Foreground service must not be exported", serviceInfo.exported)
    }

    @Test
    fun viewModelStartsWithZeroFakeDevicesAndNavigatesAcrossAllSixScreens() {
        DialMeshContainer.createForTesting().use { container ->
            val vm = MainViewModel(container)

            // Zero fake devices, relay strictly disabled by default, silent by default, microphone inactive
            assertTrue("Initial peer list must contain zero fake devices", vm.uiState.value.peers.isEmpty())
            assertFalse("Relay mode must default to false", vm.uiState.value.relayState.userConsentEnabled)
            assertFalse("Sound notifications must default to silent", vm.uiState.value.settings.soundNotificationsEnabled)
            assertTrue("Haptic feedback defaults to enabled", vm.uiState.value.settings.hapticFeedbackEnabled)
            assertFalse("No simulated call active at startup", vm.uiState.value.callUi.isCallActiveOrPending)
            assertTrue(vm.uiState.value.localNodeIdHex.length == 32)
            assertEquals(8, DialMeshScreen.entries.size)
            assertEquals(7, DialMeshScreen.entries.count { it.isPrimaryTab })

            for (screen in DialMeshScreen.entries) {
                vm.navigateTo(screen)
                assertEquals("Navigation failed for $screen", screen, vm.uiState.value.currentScreen)
            }

            // Verify coherent back navigation: DEVICES -> BLUETOOTH -> back -> DEVICES -> back -> HOME
            vm.navigateTo(DialMeshScreen.DEVICES)
            vm.navigateTo(DialMeshScreen.BLUETOOTH)
            assertEquals(DialMeshScreen.BLUETOOTH, vm.uiState.value.currentScreen)
            assertTrue(vm.navigateBack())
            assertEquals(DialMeshScreen.DEVICES, vm.uiState.value.currentScreen)
            assertTrue(vm.navigateBack())
            assertEquals(DialMeshScreen.HOME, vm.uiState.value.currentScreen)
            assertFalse(vm.navigateBack())
        }
    }

    @Test
    fun settingsUpdatesRelayConsentAndInstantEmergencyKillSwitchPropagateLive() = runBlocking {
        DialMeshContainer.createForTesting().use { container ->
            val vm = MainViewModel(container)

            vm.updateDisplayName("S25-ALPHA")
            vm.updateThemeMode(ThemeMode.DARK)
            vm.updateReduceAnimationsOverride(true)
            vm.updateAnimationIntensity(AnimationIntensity.SUBTLE)
            vm.updateHapticFeedbackEnabled(false)
            vm.updateSoundNotificationsEnabled(false)
            vm.updateBleDiscoveryEnabled(true)
            vm.updateAutoReconnectEnabled(false)
            vm.updateAudioQuality(AudioQualityProfile.HIGH_VOICE_32K)
            vm.updatePrivacyPolicy(PrivacyAuthPolicy.STRICT_VERIFIED_ONLY)
            vm.updateMaxRelayConnections(4)

            awaitCondition { vm.uiState.value.localDisplayName == "S25-ALPHA" }
            assertEquals(ThemeMode.DARK, vm.uiState.value.settings.themeMode)
            assertTrue(vm.uiState.value.settings.reduceAnimationsOverride)
            assertEquals(AnimationIntensity.SUBTLE, vm.uiState.value.settings.animationIntensity)
            assertFalse(vm.uiState.value.settings.hapticFeedbackEnabled)
            assertFalse(vm.uiState.value.settings.soundNotificationsEnabled)
            assertTrue(vm.uiState.value.settings.bleDiscoveryEnabled)
            assertFalse(vm.uiState.value.settings.autoReconnectEnabled)
            assertEquals(AudioQualityProfile.HIGH_VOICE_32K, vm.uiState.value.settings.audioQuality)
            assertEquals(PrivacyAuthPolicy.STRICT_VERIFIED_ONLY, vm.uiState.value.settings.privacyPolicy)
            assertEquals(4, vm.uiState.value.settings.maxRelayConnections)

            val report = vm.buildSanitizedDiagnosticReport()
            assertTrue(report.contains("DIALMESH ${BuildConfig.VERSION_NAME} DIAGNOSTIC REPORT"))
            assertTrue(report.contains("Bluetooth Classic"))
            assertTrue(report.contains("LE Audio"))

            // Explicit opt-in relay activation -> instant emergency stop kill switch
            vm.setRelayModeEnabled(true)
            awaitCondition { vm.uiState.value.relayState.userConsentEnabled }
            assertTrue(vm.uiState.value.relayState.userConsentEnabled)

            vm.stopRelayImmediately()
            awaitCondition { !vm.uiState.value.relayState.userConsentEnabled }
            assertFalse(vm.uiState.value.relayState.userConsentEnabled)
        }
    }

    @Test
    fun realTwoPhoneDiscoveryAndRfcommSessionConfirmationPopulateDevicesUi() = runBlocking {
        val network = SimulatedRfcommNetwork()
        DialMeshContainer.createForTesting(network, localBtAddress = "AA:BB:CC:00:00:10").use { nodeA ->
            DialMeshContainer.createForTesting(network, localBtAddress = "AA:BB:CC:00:00:20").use { nodeB ->
                nodeB.settingsRepository.updateDisplayName("NODE-BRAVO")
                nodeB.connectionManager.setLocalDisplayName("NODE-BRAVO")
                assertTrue(nodeB.connectionManager.startServer())

                val vmA = MainViewModel(nodeA)
                vmA.startBluetoothDiscovery()

                awaitCondition { vmA.uiState.value.peers.isNotEmpty() }
                val discovered = vmA.uiState.value.peers.first()
                assertEquals("AA:BB:CC:00:00:20", discovered.bluetoothAddress)

                vmA.connectRfcommToPeer(discovered)
                awaitCondition {
                    vmA.uiState.value.peers.any { it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED }
                }

                val connected = vmA.uiState.value.peers.first {
                    it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED
                }
                assertEquals(nodeB.securityManager.localIdentity.nodeIdHex, connected.nodeIdHex)
                assertEquals("NODE-BRAVO", connected.displayName)

                // DialMesh 3.0: local rename, favorites, filter & connection history persistence
                vmA.togglePeerFavorite(connected)
                vmA.savePeerAlias(connected.profileKey, "Galaxy Bureau")
                vmA.selectPeerFilter(PeerFilterTab.FAVORITES)
                awaitCondition {
                    vmA.uiState.value.peers.any { it.displayName == "Galaxy Bureau" && it.isFavorite }
                }
                assertEquals(PeerFilterTab.FAVORITES, vmA.uiState.value.activePeerFilter)
                awaitCondition { vmA.uiState.value.connectionHistory.isNotEmpty() }
            }
        }
    }

    @Test
    fun realDiagnosticSelfTestsExecuteHonestlyAndNeverFakeConnectionSuccess() = runBlocking {
        DialMeshContainer.createForTesting().use { container ->
            val vm = MainViewModel(container)

            vm.runAllDiagnosticTests()
            awaitCondition {
                !vm.uiState.value.isRunningDiagnostics &&
                    vm.uiState.value.diagnosticTestResults.size == DiagnosticTestType.entries.size
            }

            val results = vm.uiState.value.diagnosticTestResults
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.CRYPTOGRAPHY]?.status)
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.ROUTING]?.status)
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.MESSAGING_CRYPTO]?.status)
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.MESSAGING_STORAGE_QUEUE]?.status)
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.BLUETOOTH_AVAILABILITY]?.status)
            assertEquals(DiagnosticTestStatus.PASSED, results[DiagnosticTestType.DISCOVERY]?.status)
            // Zero peers connected -> CONNECTION self-test MUST honestly report NOT_TESTED (never fake PASSED)
            assertEquals(DiagnosticTestStatus.NOT_TESTED, results[DiagnosticTestType.CONNECTION]?.status)
            // LOCAL_AUDIO must execute real check (either PASSED if native Opus loaded or FAILED cleanly on JVM host)
            assertNotNull(results[DiagnosticTestType.LOCAL_AUDIO])
            assertTrue(vm.buildSanitizedDiagnosticReport().contains("Executed Self-Tests:"))
        }
    }

    @Test
    fun amoledPaletteIsStrictlyMonochromePureBlackAndGrayscale() {
        val tokens = listOf(
            AmoledPalette.PureBlack,
            AmoledPalette.SecondaryBlack,
            AmoledPalette.CardBlack,
            AmoledPalette.SecondarySurface,
            AmoledPalette.ElevatedSurface,
            AmoledPalette.SubtleBorder,
            AmoledPalette.StrongBorder,
            AmoledPalette.TextPrimary,
            AmoledPalette.TextLight,
            AmoledPalette.TextSecondary,
            AmoledPalette.TextMuted,
            AmoledPalette.DisabledSurface,
            AmoledPalette.DisabledContent,
            AmoledPalette.IconPrimary,
            AmoledPalette.IconSecondary,
            AmoledPalette.HighContrastInverse,
        )
        assertEquals(0xFF000000.toInt(), AmoledPalette.PureBlack.value.shr(32).toInt())
        assertEquals(0xFF080808.toInt(), AmoledPalette.SecondaryBlack.value.shr(32).toInt())
        assertEquals(0xFF101010.toInt(), AmoledPalette.CardBlack.value.shr(32).toInt())
        assertEquals(0xFF171717.toInt(), AmoledPalette.SecondarySurface.value.shr(32).toInt())
        assertEquals(0xFF252525.toInt(), AmoledPalette.SubtleBorder.value.shr(32).toInt())
        assertEquals(0xFFFFFFFF.toInt(), AmoledPalette.TextPrimary.value.shr(32).toInt())
        assertEquals(0xFFBDBDBD.toInt(), AmoledPalette.TextLight.value.shr(32).toInt())
        assertEquals(0xFF858585.toInt(), AmoledPalette.TextSecondary.value.shr(32).toInt())
        tokens.forEach { color ->
            assertEquals("R must equal G for strict monochrome", color.red, color.green, 0.0001f)
            assertEquals("G must equal B for strict monochrome", color.green, color.blue, 0.0001f)
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(25L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
