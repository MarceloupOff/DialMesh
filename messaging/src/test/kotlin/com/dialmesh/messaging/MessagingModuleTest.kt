package com.dialmesh.messaging

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.dialmesh.bluetooth.BluetoothConnectionConfig
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.diagnostics.InMemoryLogger
import com.dialmesh.protocol.NodeId
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.SoftwareMasterKeyWrapper
import com.dialmesh.storage.DialMeshSettings
import com.dialmesh.storage.InMemoryKeyBlobStore
import com.dialmesh.storage.InMemorySettingsRepository
import com.dialmesh.storage.InMemoryTrustedPeerStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessagingModuleTest {

    private class TestNode(
        val network: SimulatedRfcommNetwork,
        val btAddress: String,
        val displayName: String,
        val isVoiceActive: AtomicBoolean = AtomicBoolean(false),
    ) : AutoCloseable {
        val logger = InMemoryLogger(maxEntries = 500)
        val settings = InMemorySettingsRepository(DialMeshSettings(displayName = displayName))
        val trustedPeers = InMemoryTrustedPeerStore()
        val keyBlobs = InMemoryKeyBlobStore()
        val security = DialMeshSecurityManager.create(
            keyBlobStore = keyBlobs,
            trustedPeerStore = trustedPeers,
            masterKeyWrapper = SoftwareMasterKeyWrapper(),
            logger = logger,
        )
        val localNodeId = security.localNodeId
        val transport = network.createTransport(address = btAddress, deviceName = displayName)
        val connectionManager = BluetoothConnectionManager(
            localNodeId = localNodeId,
            initialDisplayName = displayName,
            transport = transport,
            config = BluetoothConnectionConfig(),
            logger = logger,
        )
        val store = InMemoryMessageStore()
        val messaging = MessagingEngine(
            securityManager = security,
            trustedPeerStore = trustedPeers,
            settingsRepository = settings,
            connectionManager = connectionManager,
            store = store,
            isVoiceCallActive = { isVoiceActive.get() },
            logger = logger,
        )

        override fun close() {
            messaging.close()
            connectionManager.close()
            security.close()
        }
    }

    @Test
    fun messageCryptoRoundTripRejectsTamperingSpoofingAndExpiration() {
        val aliceSec = DialMeshSecurityManager.create(InMemoryKeyBlobStore(), InMemoryTrustedPeerStore(), masterKeyWrapper = SoftwareMasterKeyWrapper())
        val bobSec = DialMeshSecurityManager.create(InMemoryKeyBlobStore(), InMemoryTrustedPeerStore(), masterKeyWrapper = SoftwareMasterKeyWrapper())
        val mallorySec = DialMeshSecurityManager.create(InMemoryKeyBlobStore(), InMemoryTrustedPeerStore(), masterKeyWrapper = SoftwareMasterKeyWrapper())
        try {
            val aliceId = NodeId(aliceSec.localIdentity.nodeIdBytes)
            val bobId = NodeId(bobSec.localIdentity.nodeIdBytes)
            val now = 1_700_000_000_000L
            val secretText = "Rendez-vous hors ligne à 18h30 — canal sécurisé!"

            val envelope = MessageCrypto.encryptEnvelope(
                senderIdentity = aliceSec.localIdentity,
                recipientNodeId = bobId,
                recipientStaticDhPublicKey = bobSec.localIdentity.staticDhPublicKeyBytes,
                plaintext = secretText,
                sentAtEpochMs = now,
                expiresAtEpochMs = now + 60_000L,
            )

            // Relay can peek opaque header without decrypting
            val opaque = MessageCrypto.peekOpaqueHeader(envelope)
            assertEquals(now, opaque.sentAtEpochMs)
            assertEquals(now + 60_000L, opaque.expiresAtEpochMs)

            // Bob decrypts validly
            val dec = MessageCrypto.decryptEnvelope(
                recipientIdentity = bobSec.localIdentity,
                claimedOrigin = aliceId,
                claimedDestination = bobId,
                payload = envelope,
                nowEpochMs = now + 5_000L,
            )
            assertEquals(secretText, dec.plaintext)
            assertEquals(opaque.messageIdHex, dec.messageIdHex)

            // Tampered ciphertext MUST be rejected
            val tampered = envelope.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
            try {
                MessageCrypto.decryptEnvelope(bobSec.localIdentity, aliceId, bobId, tampered, now + 5_000L)
                fail("Tampered envelope must throw SecurityException")
            } catch (_: SecurityException) {
                // Expected
            }

            // Wrong recipient (Mallory) MUST NOT be able to decrypt
            try {
                MessageCrypto.decryptEnvelope(mallorySec.localIdentity, aliceId, bobId, envelope, now + 5_000L)
                fail("Wrong recipient must be rejected")
            } catch (_: SecurityException) {
                // Expected
            }

            // Expired envelope MUST throw MessageExpiredException
            try {
                MessageCrypto.decryptEnvelope(bobSec.localIdentity, aliceId, bobId, envelope, now + 120_000L)
                fail("Expired envelope must throw MessageExpiredException")
            } catch (_: MessageExpiredException) {
                // Expected
            }

            // Signed ACK verification + tamper rejection
            val ack = MessageCrypto.encodeSignedAck(bobSec.localIdentity, aliceId, MessageAckKind.READ, dec.messageIdHex, now + 6_000L)
            val verifiedAck = MessageCrypto.verifySignedAck(bobId, aliceId, ack)
            assertEquals(MessageAckKind.READ, verifiedAck.kind)
            assertEquals(dec.messageIdHex, verifiedAck.messageIdHex)
            val tamperedAck = ack.copyOf().also { it[1] = MessageAckKind.DELIVERED.wireCode }
            try {
                MessageCrypto.verifySignedAck(bobId, aliceId, tamperedAck)
                fail("Tampered ACK must be rejected")
            } catch (_: SecurityException) {
                // Expected
            }
        } finally {
            aliceSec.close()
            bobSec.close()
            mallorySec.close()
        }
    }

    @Test
    fun twoPhoneRfcommMessagingDeliversReadsAndNeverLogsPlaintext() = runBlocking {
        val network = SimulatedRfcommNetwork()
        TestNode(network, "AA:BB:CC:11:00:01", "Galaxy-S25").use { alice ->
            TestNode(network, "AA:BB:CC:11:00:02", "Redmi-13C").use { bob ->
                assertTrue(bob.connectionManager.startServer())
                assertTrue(alice.connectionManager.connectToAddress("AA:BB:CC:11:00:02").isSuccess)

                // Wait for automatic signed MESSAGE_KEY_EXCHANGE
                val bobHex = bob.localNodeId.toHex()
                val aliceHex = alice.localNodeId.toHex()
                awaitCondition(
                    label = "Alice receives Bob's DH public key",
                    diagnostics = { "alicePeer=${alice.trustedPeers.getPeer(bobHex)}" },
                ) { alice.trustedPeers.getPeer(bobHex)?.dhPublicKeyBase64?.isNotBlank() == true }
                awaitCondition(
                    label = "Bob receives Alice's DH public key",
                    diagnostics = { "bobPeer=${bob.trustedPeers.getPeer(aliceHex)}" },
                ) { bob.trustedPeers.getPeer(aliceHex)?.dhPublicKeyBase64?.isNotBlank() == true }

                // Simulate active voice call coexistence during message send
                alice.isVoiceActive.set(true)
                val secretPhrase = "TOP_SECRET_OFFLINE_TEXT_9942"
                val sendRes = alice.messaging.sendTextMessage(bobHex, secretPhrase)
                assertTrue("Send should succeed: ${sendRes.exceptionOrNull()}", sendRes.isSuccess)
                val sentId = sendRes.getOrThrow().messageIdHex

                // Wait for Bob to receive & Alice to get signed DELIVERED receipt
                awaitCondition(
                    label = "Bob receives E2EE message",
                    diagnostics = { "bobMsgs=${bob.messaging.snapshot.value.messagesByConversation[aliceHex]?.size ?: 0}" },
                ) {
                    bob.messaging.snapshot.value.messagesByConversation[aliceHex]?.any { it.messageIdHex == sentId && it.bodyText == secretPhrase } == true
                }
                awaitCondition(
                    label = "Alice receives DELIVERED receipt",
                    diagnostics = { "aliceStatus=${alice.messaging.snapshot.value.messagesByConversation[bobHex]?.firstOrNull { it.messageIdHex == sentId }?.status}" },
                ) {
                    alice.messaging.snapshot.value.messagesByConversation[bobHex]?.firstOrNull { it.messageIdHex == sentId }?.status == MessageDeliveryStatus.DELIVERED
                }

                // Bob marks conversation read -> Alice gets signed READ receipt
                bob.messaging.markConversationRead(aliceHex)
                awaitCondition(
                    label = "Alice receives READ receipt",
                    diagnostics = { "aliceStatus=${alice.messaging.snapshot.value.messagesByConversation[bobHex]?.firstOrNull { it.messageIdHex == sentId }?.status}" },
                ) {
                    alice.messaging.snapshot.value.messagesByConversation[bobHex]?.firstOrNull { it.messageIdHex == sentId }?.status == MessageDeliveryStatus.READ
                }

                // CRITICAL PRIVACY CHECK: Plaintext MUST NEVER appear in any diagnostic logs on either phone!
                val allLogsAlice = alice.logger.entries.value.joinToString("\n") { it.message }
                val allLogsBob = bob.logger.entries.value.joinToString("\n") { it.message }
                assertFalse("Alice logs leaked plaintext!", allLogsAlice.contains(secretPhrase))
                assertFalse("Bob logs leaked plaintext!", allLogsBob.contains(secretPhrase))
            }
        }
    }

    @Test
    fun offlineQueueRetriesAndDeliversAutomaticallyAfterRfcommReconnection() = runBlocking {
        val network = SimulatedRfcommNetwork()
        TestNode(network, "AA:BB:CC:22:00:01", "Node-A").use { alice ->
            TestNode(network, "AA:BB:CC:22:00:02", "Node-B").use { bob ->
                assertTrue(bob.connectionManager.startServer())
                assertTrue(alice.connectionManager.connectToAddress("AA:BB:CC:22:00:02").isSuccess)
                val bobHex = bob.localNodeId.toHex()
                val aliceHex = alice.localNodeId.toHex()
                awaitCondition(
                    label = "Initial key exchange: Alice learns Bob's DH public key",
                    diagnostics = {
                        "aliceConnectedPeers=${alice.connectionManager.state.value.connectedPeers.keys}, " +
                            "alicePeerRecord=${alice.trustedPeers.getPeer(bobHex)}"
                    },
                ) { alice.trustedPeers.getPeer(bobHex)?.dhPublicKeyBase64?.isNotBlank() == true }

                // Disconnect Bob -> send message while offline -> must remain PENDING in queue
                alice.connectionManager.disconnectPeer(bob.localNodeId, "Bluetooth coupé")
                awaitCondition(
                    label = "Disconnect: both Alice and Bob observe RFCOMM disconnect",
                    diagnostics = {
                        "aliceConnectedPeers=${alice.connectionManager.state.value.connectedPeers.keys}, " +
                            "bobConnectedPeers=${bob.connectionManager.state.value.connectedPeers.keys}"
                    },
                ) {
                    !alice.connectionManager.state.value.connectedPeers.containsKey(bob.localNodeId) &&
                        !bob.connectionManager.state.value.connectedPeers.containsKey(alice.localNodeId)
                }

                val queuedRes = alice.messaging.sendTextMessage(bobHex, "Message différé hors ligne")
                assertTrue(queuedRes.isSuccess)
                val msgId = queuedRes.getOrThrow().messageIdHex
                assertEquals(MessageDeliveryStatus.PENDING, alice.messaging.store.getMessage(msgId)?.status)
                assertEquals(1, alice.messaging.snapshot.value.pendingOutboundCount)

                // Reconnect RFCOMM -> automatic flush delivers message and transitions to DELIVERED
                assertTrue(alice.connectionManager.connectToAddress("AA:BB:CC:22:00:02").isSuccess)
                awaitCondition(
                    label = "Reconnect flush: Bob receives queued message",
                    diagnostics = {
                        "aliceConnected=${alice.connectionManager.state.value.connectedPeers.containsKey(bob.localNodeId)}, " +
                            "bobConnected=${bob.connectionManager.state.value.connectedPeers.containsKey(alice.localNodeId)}, " +
                            "alicePending=${alice.messaging.snapshot.value.pendingOutboundCount}, " +
                            "aliceMsgStatus=${alice.messaging.store.getMessage(msgId)?.status}, " +
                            "bobMsgsCount=${bob.messaging.snapshot.value.messagesByConversation[aliceHex]?.size ?: 0}"
                    },
                ) {
                    bob.messaging.snapshot.value.messagesByConversation[aliceHex]?.any { it.messageIdHex == msgId } == true
                }
                awaitCondition(
                    label = "Reconnect ACK: Alice message transitions to DELIVERED",
                    diagnostics = {
                        "aliceMsgStatus=${alice.messaging.store.getMessage(msgId)?.status}, " +
                            "alicePending=${alice.messaging.snapshot.value.pendingOutboundCount}, " +
                            "aliceLastError=${alice.messaging.snapshot.value.lastTransportError}"
                    },
                ) {
                    alice.messaging.store.getMessage(msgId)?.status == MessageDeliveryStatus.DELIVERED
                }
                assertEquals(0, alice.messaging.snapshot.value.pendingOutboundCount)
            }
        }
    }

    @Test
    fun sqliteStorePersistsAcrossRestartsAndMigratesV2ToV3Cleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_dialmesh_msg_mig_${System.nanoTime()}.db"

        // 1. Create a v2 database manually (with legacy relay_spool table) and insert a conversation & message
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2Db ->
            DialMeshMessagingDbHelper.createV1Tables(v2Db)
            DialMeshMessagingDbHelper.applyMigrationV1ToV2(v2Db)
            v2Db.version = 2
            v2Db.execSQL(
                "INSERT INTO conversations(conversation_id, peer_display_name, is_favorite, unread_count, last_message_preview, last_message_at_ms, created_at_ms) " +
                    "VALUES('0123456789abcdef0123456789abcdef', 'Peer-V2', 1, 0, 'Avant migration', 1000, 900)",
            )
            v2Db.execSQL(
                "INSERT INTO messages(message_id, conversation_id, direction, body_text, sent_at_ms, expires_at_ms, status, retry_count, is_relayed) " +
                    "VALUES('aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', '0123456789abcdef0123456789abcdef', 'OUTBOUND', 'Avant migration', 1000, 9999999999999, 'DELIVERED', 0, 0)",
            )
        }

        // 2. Open SqliteMessageStore (schema v3) -> must drop relay_spool & preserve existing rows!
        val store1 = SqliteMessageStore(context, dbName)
        try {
            val loaded = store1.getMessage("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            assertNotNull("V2 message must survive v2->v3 migration", loaded)
            assertEquals("Avant migration", loaded?.bodyText)
            assertTrue(store1.snapshot.value.conversations.first().isFavorite)
        } finally {
            store1.close()
        }

        // 3. Verify relay_spool table no longer exists and data is still persisted across restarts
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(3, db.version)
            db.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='relay_spool'",
                null,
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }

        SqliteMessageStore(context, dbName).use { store2 ->
            val reloaded = store2.getMessage("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            assertNotNull(reloaded)
            assertEquals(MessageDeliveryStatus.DELIVERED, reloaded?.status)
            store2.deleteMessage("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            assertEquals(0, store2.snapshot.value.messagesByConversation["0123456789abcdef0123456789abcdef"].orEmpty().size)
        }
    }

    private suspend fun awaitCondition(
        label: String,
        timeoutMs: Long = 8_000L,
        diagnostics: suspend () -> String = { "" },
        predicate: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(25L)
        }
        val satisfied = predicate()
        if (!satisfied) {
            val diag = runCatching { diagnostics() }.getOrElse { "diagnostics error: ${it.message}" }
            val suffix = if (diag.isNotBlank()) " | state=[$diag]" else ""
            assertTrue("Condition [$label] timed out after ${timeoutMs}ms$suffix", false)
        }
    }
}
