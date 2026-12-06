package com.dialmesh.storage

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageModuleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultSettingsRequireExplicitRelayConsentAndClampBounds() {
        val defaults = DialMeshSettings()
        assertFalse("Relay mode MUST default to false", defaults.relayModeEnabled)
        assertTrue(defaults.modemSoundEnabled)
        assertEquals(0.75f, defaults.modemVolume, 0.0001f)
        assertEquals(AudioQualityProfile.BALANCED_20K, defaults.audioQuality)
        assertEquals(PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE, defaults.privacyPolicy)

        val outOfBounds = DialMeshSettings(
            displayName = "   ",
            modemVolume = 4.2f,
            maxRelayConnections = 99,
        ).normalized()
        assertEquals(DialMeshSettings.DEFAULT_DISPLAY_NAME, outOfBounds.displayName)
        assertEquals(1.0f, outOfBounds.modemVolume, 0.0001f)
        assertEquals(DialMeshSettings.MAX_RELAY_CONNECTIONS, outOfBounds.maxRelayConnections)
    }

    @Test
    fun dataStoreSettingsRepositoryPersistsAndReloadsAcrossInstances() = runTest {
        val storeFile = File(tempFolder.newFolder("ds"), "test_settings.preferences_pb")

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds1 = DataStoreSettingsRepository.createDataStoreForFile(file = storeFile, scope = scope1)
        val repo1 = DataStoreSettingsRepository(dataStore = ds1, scope = scope1)

        assertFalse(repo1.awaitLoaded().relayModeEnabled)

        repo1.updateDisplayName("RETRO-MODEM-01")
        repo1.updateModemSoundEnabled(false)
        repo1.updateModemVolume(0.42f)
        repo1.updateAudioQuality(AudioQualityProfile.LOW_BANDWIDTH_12K)
        repo1.updateRelayModeEnabled(true)
        repo1.updateMaxRelayConnections(4)
        repo1.updatePrivacyPolicy(PrivacyAuthPolicy.STRICT_VERIFIED_ONLY)
        repo1.updatePersistentNotificationsEnabled(false)
        repo1.updateVerboseDiagnosticsEnabled(true)

        scope1.coroutineContext[Job]?.cancelAndJoin()

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds2 = DataStoreSettingsRepository.createDataStoreForFile(file = storeFile, scope = scope2)
        val repo2 = DataStoreSettingsRepository(dataStore = ds2, scope = scope2)
        val reloaded = repo2.awaitLoaded()

        assertEquals("RETRO-MODEM-01", reloaded.displayName)
        assertFalse(reloaded.modemSoundEnabled)
        assertEquals(0.42f, reloaded.modemVolume, 0.001f)
        assertEquals(AudioQualityProfile.LOW_BANDWIDTH_12K, reloaded.audioQuality)
        assertTrue(reloaded.relayModeEnabled)
        assertEquals(4, reloaded.maxRelayConnections)
        assertEquals(PrivacyAuthPolicy.STRICT_VERIFIED_ONLY, reloaded.privacyPolicy)
        assertFalse(reloaded.persistentNotificationsEnabled)
        assertTrue(reloaded.verboseDiagnosticsEnabled)

        scope2.coroutineContext[Job]?.cancelAndJoin()
    }

    @Test
    fun fileTrustedPeerStorePersistsPeersVerificationAndLocalMetadata() = runTest {
        val trustDir = tempFolder.newFolder("trust")
        val store1 = FileTrustedPeerStore(storageDir = trustDir)

        val localMeta = LocalNodeMetadata(
            nodeIdHex = "AABBCCDDEEFF00112233445566778899",
            signingPublicKeyBase64 = "ed25519PubBase64==",
            dhPublicKeyBase64 = "x25519PubBase64==",
            createdAtEpochMs = 1_700_000_000_000L,
        )
        store1.saveLocalMetadata(localMeta)

        val peer = TrustedPeerRecord(
            nodeIdHex = "11223344556677889900AABBCCDDEEFF",
            displayName = "ALICE-S25",
            signingPublicKeyBase64 = "peerSignPub==",
            dhPublicKeyBase64 = "peerDhPub==",
            safetyFingerprint = "12345-67890-54321",
            verifiedByUser = false,
            firstSeenEpochMs = 1_000L,
            lastSeenEpochMs = 2_000L,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF",
        )
        store1.upsertPeer(peer)
        assertTrue(store1.setPeerVerified("11223344556677889900aabbccddeeff", true))
        assertTrue(store1.updateLastSeen("11223344556677889900AABBCCDDEEFF", 9_500L))

        // Reload fresh instance from disk
        val store2 = FileTrustedPeerStore(storageDir = trustDir)
        val reloadedMeta = store2.getLocalMetadata()
        assertNotNull(reloadedMeta)
        assertEquals("aabbccddeeff00112233445566778899", reloadedMeta!!.nodeIdHex)

        val reloadedPeer = store2.getPeer("11223344556677889900AABBCCDDEEFF")
        assertNotNull(reloadedPeer)
        assertTrue(reloadedPeer!!.verifiedByUser)
        assertEquals(9_500L, reloadedPeer.lastSeenEpochMs)
        assertEquals("ALICE-S25", reloadedPeer.displayName)

        assertTrue(store2.removePeer(reloadedPeer.nodeIdHex))
        assertNull(store2.getPeer(reloadedPeer.nodeIdHex))
    }

    @Test
    fun keyBlobStoreRoundTripsDeletesAndRejectsPathTraversal() = runTest {
        val blobDir = tempFolder.newFolder("blobs")
        val blobStore = FileKeyBlobStore(blobDir)
        val sampleCiphertext = byteArrayOf(10, 20, 30, 40, 50, 60)

        assertFalse(blobStore.exists("identity_ed25519"))
        blobStore.writeBlob("identity_ed25519", sampleCiphertext)
        assertTrue(blobStore.exists("identity_ed25519"))
        assertArrayEquals(sampleCiphertext, blobStore.readBlob("identity_ed25519"))

        assertTrue(blobStore.deleteBlob("identity_ed25519"))
        assertFalse(blobStore.exists("identity_ed25519"))
        assertNull(blobStore.readBlob("identity_ed25519"))

        val invalidAttempt = runCatching {
            blobStore.writeBlob("../escape", byteArrayOf(1, 2, 3))
        }
        assertTrue(invalidAttempt.isFailure)
    }
}
