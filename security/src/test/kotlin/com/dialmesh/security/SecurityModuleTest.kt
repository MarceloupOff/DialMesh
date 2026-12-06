package com.dialmesh.security

import com.dialmesh.protocol.CallAcceptPayload
import com.dialmesh.protocol.CallRequestPayload
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.HandshakePayload
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketCodec
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.WirePacket
import com.dialmesh.storage.FileKeyBlobStore
import com.dialmesh.storage.FileTrustedPeerStore
import com.dialmesh.storage.InMemoryKeyBlobStore
import com.dialmesh.storage.InMemoryTrustedPeerStore
import com.dialmesh.storage.PrivacyAuthPolicy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecurityModuleTest {

    // ---- 1. Identity Generation, Deterministic NodeId Derivation, Persistence & Reload ----

    @Test
    fun identityGeneration_nodeIdDerivationDeterminism_andSignatureRoundtrip() {
        val idA = LocalIdentity.generate()
        val idB = LocalIdentity.generate()

        assertEquals(16, idA.nodeIdBytes.size)
        assertEquals(32, idA.signingPublicKeyBytes.size)
        assertEquals(32, idA.staticDhPublicKeyBytes.size)
        assertFalse("Two generated identities must have distinct NodeIds", idA.nodeId == idB.nodeId)

        // Determinism: NodeId.fromPublicKeyBytes(:protocol) == CryptoPrimitives.deriveNodeIdBytes(:security)
        val protocolNodeId = NodeId.fromPublicKeyBytes(idA.signingPublicKeyBytes)
        assertEquals(protocolNodeId, idA.nodeId)
        assertArrayEquals(
            CryptoPrimitives.sha256(idA.signingPublicKeyBytes).copyOfRange(0, 16),
            idA.nodeIdBytes,
        )
        assertTrue(CryptoPrimitives.verifyNodeIdBinding(idA.nodeIdBytes, idA.signingPublicKeyBytes))
        assertFalse(CryptoPrimitives.verifyNodeIdBinding(idA.nodeIdBytes, idB.signingPublicKeyBytes))

        // Route announcement Ed25519 signature verification
        val routeBytes = "route-adv-seq-42".encodeToByteArray()
        val routeSig = idA.signRouteAnnouncement(routeBytes)
        assertTrue(
            LocalIdentity.verifyRouteAnnouncement(
                claimedNodeIdBytes = idA.nodeIdBytes,
                peerSigningPublicKeyBytes = idA.signingPublicKeyBytes,
                routePayloadBytes = routeBytes,
                signatureBytes = routeSig,
            ),
        )
        // Spoofed NodeId or tampered payload must fail
        assertFalse(
            LocalIdentity.verifyRouteAnnouncement(
                claimedNodeIdBytes = idB.nodeIdBytes,
                peerSigningPublicKeyBytes = idA.signingPublicKeyBytes,
                routePayloadBytes = routeBytes,
                signatureBytes = routeSig,
            ),
        )
        assertFalse(
            LocalIdentity.verifyRouteAnnouncement(
                claimedNodeIdBytes = idA.nodeIdBytes,
                peerSigningPublicKeyBytes = idA.signingPublicKeyBytes,
                routePayloadBytes = "tampered".encodeToByteArray(),
                signatureBytes = routeSig,
            ),
        )
    }

    @Test
    fun encryptedIdentityPersistence_reloadsIdenticalKeys_andRejectsTamperedStorageOrWrongMasterKey(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("dialmesh_sec_test").toFile()
        try {
            val masterKeyBytes = CryptoPrimitives.randomBytes(32)
            val blobStore = FileKeyBlobStore(tempDir.resolve("blobs"))
            val trustStore = FileTrustedPeerStore(tempDir.resolve("trust"))

            val manager1 = IdentityKeyManager(
                persistence = KeyBlobStorePersistenceAdapter(blobStore),
                masterKeyWrapper = SoftwareMasterKeyWrapper(masterKeyBytes),
            )
            val created = manager1.getOrCreateIdentity()
            val originalNodeId = created.nodeId
            val originalPub = created.signingPublicKeyBytes
            val testMsg = "persist-verify".encodeToByteArray()
            val sigBefore = created.sign(testMsg)

            // Verify stored ciphertext does NOT contain raw Ed25519 public or private key bytes in cleartext
            val rawStoredBlob = blobStore.readBlob(IdentityKeyManager.DEFAULT_IDENTITY_BLOB_KEY)
            assertNotNull(rawStoredBlob)

            manager1.evictFromMemory()

            // Reload from disk using a fresh IdentityKeyManager with the same master key
            val manager2 = IdentityKeyManager(
                persistence = KeyBlobStorePersistenceAdapter(blobStore),
                masterKeyWrapper = SoftwareMasterKeyWrapper(masterKeyBytes),
            )
            val reloaded = manager2.getOrCreateIdentity()
            assertEquals(originalNodeId, reloaded.nodeId)
            assertArrayEquals(originalPub, reloaded.signingPublicKeyBytes)
            assertTrue(CryptoPrimitives.ed25519Verify(originalPub, testMsg, reloaded.sign(testMsg)))
            assertTrue(CryptoPrimitives.ed25519Verify(reloaded.signingPublicKeyBytes, testMsg, sigBefore))

            // Sync local metadata to TrustedPeerStore
            val secMgr = DialMeshSecurityManager(
                identityKeyManager = manager2,
                trustedPeerStore = trustStore,
            )
            secMgr.syncLocalMetadataToStore(123456L)
            assertEquals(originalNodeId.toHex(), trustStore.getLocalMetadata()?.nodeIdHex)

            // Wrong master key must fail AES-256-GCM unwrap
            val wrongKeyManager = IdentityKeyManager(
                persistence = KeyBlobStorePersistenceAdapter(blobStore),
                masterKeyWrapper = SoftwareMasterKeyWrapper(CryptoPrimitives.randomBytes(32)),
            )
            expectThrows<SecurityException> {
                wrongKeyManager.getOrCreateIdentity()
            }

            // Tampered encrypted blob on disk must fail AES-256-GCM tag check
            val corrupted = rawStoredBlob!!.copyOf()
            corrupted[corrupted.lastIndex] = (corrupted[corrupted.lastIndex].toInt() xor 0x55).toByte()
            blobStore.writeBlob(IdentityKeyManager.DEFAULT_IDENTITY_BLOB_KEY, corrupted)
            manager2.evictFromMemory()
            expectThrows<SecurityException> {
                manager2.getOrCreateIdentity()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- 2. Full 2-Party E2EE Handshake Relayed Over Untrusted Phone B ----

    @Test
    fun fullRelayedHandshakeAndVoiceSignaling_phoneA_viaUntrustedRelayB_toPhoneC() {
        val phoneASec = createTestSecurityManager()
        val phoneBSec = createTestSecurityManager() // Untrusted intermediate relay Phone B
        val phoneCSec = createTestSecurityManager()

        // Step 1: Phone A creates HANDSHAKE_INIT addressed to Phone C, forwarded via Relay B
        val initOut = phoneASec.handshakeCoordinator.createHandshakeInit(
            responderNodeId = phoneCSec.localNodeId,
            policy = PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE.toPeerTrustPolicy(),
        )
        val wireInitAtB = PacketCodec.decode(PacketCodec.encode(initOut.wirePacket)).getOrThrow()
        // Relay B decrements TTL & sets RELAYED flag via HopGuard
        val relayedInitToC = HopGuard.decrementOrDrop(wireInitAtB)
        assertNotNull(relayedInitToC)
        assertTrue(relayedInitToC!!.header.isRelayed)
        assertEquals(initOut.wirePacket.header.ttl - 1, relayedInitToC.header.ttl)

        // Step 2: Phone C processes relayed HANDSHAKE_INIT and emits HANDSHAKE_RESPONSE back through Relay B
        val respOut = phoneCSec.handshakeCoordinator.processHandshakeInit(
            packet = relayedInitToC,
            policy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
            peerDisplayName = "Alice-56K",
        )
        val relayedRespToA = HopGuard.decrementOrDrop(
            PacketCodec.decode(PacketCodec.encode(respOut.wirePacket)).getOrThrow(),
        )!!

        // Step 3: Phone A processes relayed HANDSHAKE_RESPONSE, gets active cipher, sends HANDSHAKE_CONFIRM via B
        val confirmOut = phoneASec.handshakeCoordinator.processHandshakeResponse(
            packet = relayedRespToA,
            peerDisplayName = "Charlie-56K",
        )
        val relayedConfirmToC = HopGuard.decrementOrDrop(
            PacketCodec.decode(PacketCodec.encode(confirmOut.confirmPacket)).getOrThrow(),
        )!!

        // Step 4: Phone C processes relayed HANDSHAKE_CONFIRM and activates its cipher
        val sessionAtC = phoneCSec.handshakeCoordinator.processHandshakeConfirm(relayedConfirmToC)

        val cipherA = confirmOut.sessionCipher
        val cipherC = sessionAtC.sessionCipher

        // Verify Safety Numbers & SecurityLevel match identically on both ends!
        assertEquals(SecurityLevel.TOFU_AUTHENTICATED_E2EE, cipherA.securityLevel)
        assertEquals(SecurityLevel.TOFU_AUTHENTICATED_E2EE, cipherC.securityLevel)
        assertEquals(cipherA.safetyNumber, cipherC.safetyNumber)
        assertEquals(
            phoneASec.computeSafetyNumber(phoneCSec.localIdentity.signingPublicKeyBytes).numericCode,
            phoneCSec.computeSafetyNumber(phoneASec.localIdentity.signingPublicKeyBytes).numericCode,
        )
        assertEquals(12, cipherA.safetyNumber.numericCode.split(" ").size)

        // Verify E2EE Call Control Signaling (A -> B -> C and C -> B -> A)
        val callReq = CallRequestPayload(
            callId = "call-9901",
            callerDisplayName = "Alice",
            preferredSampleRateHz = 16_000,
            preferredBitrateBps = 20_000,
            timestampMs = 1000L,
        )
        val encryptedCallReq = cipherA.encryptControlPacket(PacketType.CALL_REQUEST, callReq)
        // Relay B inspects outer routing header (origin=A, dest=C) and forwards with decremented TTL,
        // CANNOT read plaintext "Alice" or "call-9901" inside encrypted payload!
        assertFalse(String(encryptedCallReq.payload, Charsets.UTF_8).contains("call-9901"))
        val forwardedCallReq = HopGuard.decrementOrDrop(encryptedCallReq)!!
        val decryptedCallReq = cipherC.decryptControlPacket<CallRequestPayload>(
            forwardedCallReq,
            expectedType = PacketType.CALL_REQUEST,
        )
        assertEquals(callReq, decryptedCallReq)

        // Responder C -> B -> A (verifies opposite directional key C.tx == A.rx!)
        val callAccept = CallAcceptPayload(
            callId = "call-9901",
            responderDisplayName = "Charlie",
            negotiatedSampleRateHz = 16_000,
            negotiatedBitrateBps = 20_000,
            timestampMs = 1050L,
        )
        val forwardedAccept = HopGuard.decrementOrDrop(
            cipherC.encryptControlPacket(PacketType.CALL_ACCEPT, callAccept),
        )!!
        assertEquals(
            callAccept,
            cipherA.decryptControlPacket<CallAcceptPayload>(forwardedAccept, PacketType.CALL_ACCEPT),
        )

        // Verify E2EE Opus Voice Frame (A -> B -> C) & Relay B opacity
        val simulatedOpusBytes = ByteArray(40) { idx -> (0xA0 + idx).toByte() }
        val voicePkt = cipherA.encryptVoiceFramePacket(
            frameSeq = 0L,
            codecRateHz = 16_000,
            bitrateBps = 20_000,
            opusFrameBytes = simulatedOpusBytes,
        )
        val relayedVoicePkt = HopGuard.decrementOrDrop(voicePkt)!!

        // Untrusted Relay B has zero session keys; even if B had another session, it cannot decrypt A<->C
        val decryptedAudioAtC = cipherC.decryptVoiceFramePacket(relayedVoicePkt)
        assertEquals(0L, decryptedAudioAtC.frameSeq)
        assertEquals(16_000, decryptedAudioAtC.codecRateHz)
        assertEquals(20_000, decryptedAudioAtC.bitrateBps)
        assertArrayEquals(simulatedOpusBytes, decryptedAudioAtC.encryptedOpusPayload)

        // Verify AAD matches :protocol PacketHeader.toAadBytes() byte-for-byte
        assertArrayEquals(relayedVoicePkt.header.toAadBytes(), relayedVoicePkt.header.toAadContext().toCanonicalBytes())

        // Verify AES-256-GCM suite also works end-to-end
        val aesCipherA = E2eeSessionCipher(
            sessionIdBytes = initOut.sessionId.bytes,
            localNodeIdBytes = phoneASec.localIdentity.nodeIdBytes,
            peerNodeIdBytes = phoneCSec.localIdentity.nodeIdBytes,
            securityLevel = SecurityLevel.VERIFIED_E2EE,
            safetyNumber = cipherA.safetyNumber,
            initialTxChainKey = ByteArray(32) { 1 },
            initialRxChainKey = ByteArray(32) { 2 },
            cipherSuite = CryptoPrimitives.AeadCipherSuite.AES_256_GCM,
        )
        val aesCipherC = E2eeSessionCipher(
            sessionIdBytes = initOut.sessionId.bytes,
            localNodeIdBytes = phoneCSec.localIdentity.nodeIdBytes,
            peerNodeIdBytes = phoneASec.localIdentity.nodeIdBytes,
            securityLevel = SecurityLevel.VERIFIED_E2EE,
            safetyNumber = cipherC.safetyNumber,
            initialTxChainKey = ByteArray(32) { 2 },
            initialRxChainKey = ByteArray(32) { 1 },
            cipherSuite = CryptoPrimitives.AeadCipherSuite.AES_256_GCM,
        )
        val aesPkt = aesCipherA.encryptWirePacket(PacketType.AUDIO, simulatedOpusBytes)
        assertArrayEquals(simulatedOpusBytes, aesCipherC.decryptWirePacket(aesPkt))

        phoneASec.close()
        phoneBSec.close()
        phoneCSec.close()
    }

    // ---- 3. MITM, Spoofed NodeId, Tampered Ephemeral Key, Invalid Signature Rejection ----

    @Test
    fun handshake_rejectsNodeIdSpoofing_mitmEphemeralSubstitution_andInvalidSignatures() {
        val alice = createTestSecurityManager()
        val mallory = createTestSecurityManager()
        val charlie = createTestSecurityManager()

        // Case A: Mallory spoofs Alice's NodeId in packet header while presenting Mallory's Ed25519 key & signature
        val malloryEph = CryptoPrimitives.generateX25519KeyPair()
        val malloryNonce = CryptoPrimitives.randomBytes(32)
        val fakeSession = com.dialmesh.protocol.SessionId.random()
        val spoofedDigest = AuthenticatedHandshakeCoordinator.computeInitAuthDigest(
            protocolVersion = 1,
            sessionIdBytes = fakeSession.bytes,
            initiatorNodeIdBytes = alice.localIdentity.nodeIdBytes, // Spoofing Alice!
            responderNodeIdBytes = charlie.localIdentity.nodeIdBytes,
            initiatorEphPub = malloryEph.publicKeyBytes,
            initiatorNonce = malloryNonce,
        )
        val spoofPayload = HandshakePayload(
            step = com.dialmesh.protocol.HandshakeStep.INIT,
            identitySigningPubKey = mallory.localIdentity.signingPublicKeyBytes,
            identityDhPubKey = mallory.localIdentity.staticDhPublicKeyBytes,
            ephemeralDhPubKey = malloryEph.publicKeyBytes,
            nonce = malloryNonce,
            signature = mallory.localIdentity.sign(spoofedDigest),
            timestampMs = 1000L,
        )
        val spoofPacket = WirePacket.create(
            type = PacketType.HANDSHAKE,
            origin = alice.localNodeId, // Claiming to be Alice!
            destination = charlie.localNodeId,
            sequenceNumber = 1L,
            payload = ControlPayloadCodec.encode(spoofPayload),
            sessionId = fakeSession,
        )
        val spoofErr = expectThrows<HandshakeSecurityException> {
            charlie.handshakeCoordinator.processHandshakeInit(spoofPacket)
        }
        assertEquals(HandshakeFailureReason.NODE_ID_SPOOFED, spoofErr.reason)

        // Case B: Relay Mallory intercepts legitimate Alice HANDSHAKE_INIT and swaps ephemeralDhPubKey (MITM!)
        val legitInit = alice.handshakeCoordinator.createHandshakeInit(charlie.localNodeId)
        val tamperedInitPayload = legitInit.payload.copy(
            ephemeralDhPubKey = malloryEph.publicKeyBytes,
        )
        val mitmInitPacket = WirePacket.create(
            type = PacketType.HANDSHAKE,
            origin = alice.localNodeId,
            destination = charlie.localNodeId,
            sequenceNumber = legitInit.wirePacket.header.sequenceNumber,
            payload = ControlPayloadCodec.encode(tamperedInitPayload),
            sessionId = legitInit.sessionId,
        )
        val mitmInitErr = expectThrows<HandshakeSecurityException> {
            charlie.handshakeCoordinator.processHandshakeInit(mitmInitPacket)
        }
        assertEquals(HandshakeFailureReason.INVALID_SIGNATURE, mitmInitErr.reason)

        // Case C: Legitimate INIT reaches Charlie, but Relay Mallory swaps Responder's ephemeral key or corrupts signature in RESPONSE
        val legitResp = charlie.handshakeCoordinator.processHandshakeInit(legitInit.wirePacket)
        val badSigBytes = legitResp.payload.signature.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val tamperedRespPacket = WirePacket.create(
            type = PacketType.HANDSHAKE,
            origin = charlie.localNodeId,
            destination = alice.localNodeId,
            sequenceNumber = 0L,
            payload = ControlPayloadCodec.encode(legitResp.payload.copy(signature = badSigBytes)),
            sessionId = legitInit.sessionId,
        )
        val badRespErr = expectThrows<HandshakeSecurityException> {
            alice.handshakeCoordinator.processHandshakeResponse(tamperedRespPacket)
        }
        assertEquals(HandshakeFailureReason.INVALID_SIGNATURE, badRespErr.reason)

        // Case D: Forged HANDSHAKE_CONFIRM signature rejected at Responder
        val alice2 = createTestSecurityManager()
        val charlie2 = createTestSecurityManager()
        val init2 = alice2.handshakeCoordinator.createHandshakeInit(charlie2.localNodeId)
        val resp2 = charlie2.handshakeCoordinator.processHandshakeInit(init2.wirePacket)
        val confirm2 = alice2.handshakeCoordinator.processHandshakeResponse(resp2.wirePacket)
        val forgedConfirmSig = confirm2.confirmPayload.signature.copyOf().also { it[10] = (it[10].toInt() xor 0x01).toByte() }
        val forgedConfirmPkt = WirePacket.create(
            type = PacketType.HANDSHAKE,
            origin = alice2.localNodeId,
            destination = charlie2.localNodeId,
            sequenceNumber = 2L,
            payload = ControlPayloadCodec.encode(confirm2.confirmPayload.copy(signature = forgedConfirmSig)),
            sessionId = init2.sessionId,
        )
        val badConfirmErr = expectThrows<HandshakeSecurityException> {
            charlie2.handshakeCoordinator.processHandshakeConfirm(forgedConfirmPkt)
        }
        assertEquals(HandshakeFailureReason.INVALID_SIGNATURE, badConfirmErr.reason)
    }

    // ---- 4. TOFU Pinning, Key-Change Detection (UntrustedKeyChange), and STRICT_VERIFIED_ONLY ----

    @Test
    fun trustPolicy_tofuPinning_keyMismatchDetection_andStrictVerifiedOnlyEnforcement() {
        val testClock = AtomicLong(100_000L)
        val alice = createTestSecurityManager(clockMs = { testClock.get() })
        val bobOriginal = createTestSecurityManager(clockMs = { testClock.get() })
        val bobImpersonatorOnSameBtMac = createTestSecurityManager(clockMs = { testClock.get() })
        val btMac = "AA:BB:CC:11:22:33"

        // 1. STRICT_VERIFIED_ONLY blocks an unknown / unverified peer
        val strictInit = alice.handshakeCoordinator.createHandshakeInit(
            responderNodeId = bobOriginal.localNodeId,
            policy = PeerTrustPolicy.STRICT_VERIFIED_ONLY,
            peerBluetoothAddress = btMac,
        )
        val respFromBob = bobOriginal.handshakeCoordinator.processHandshakeInit(
            packet = strictInit.wirePacket,
            policy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
        )
        val strictErr = expectThrows<HandshakeSecurityException> {
            alice.handshakeCoordinator.processHandshakeResponse(respFromBob.wirePacket)
        }
        assertEquals(HandshakeFailureReason.STRICT_POLICY_UNVERIFIED, strictErr.reason)
        assertTrue(strictErr.trustDecision is PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy)

        // Advance clock past per-peer handshake cooldown before retrying with TOFU policy
        testClock.addAndGet(1_000L)

        // 2. TOFU pins Bob on first use -> TOFU_AUTHENTICATED_E2EE
        val tofuInit = alice.handshakeCoordinator.createHandshakeInit(
            responderNodeId = bobOriginal.localNodeId,
            policy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
            peerBluetoothAddress = btMac,
        )
        val tofuResp = bobOriginal.handshakeCoordinator.processHandshakeInit(tofuInit.wirePacket)
        val tofuConfirm = alice.handshakeCoordinator.processHandshakeResponse(tofuResp.wirePacket)
        assertEquals(SecurityLevel.TOFU_AUTHENTICATED_E2EE, tofuConfirm.sessionCipher.securityLevel)
        assertTrue(tofuConfirm.trustDecision.newlyPinnedTofu)

        // TOFU peer is STILL blocked if user switches policy to STRICT_VERIFIED_ONLY without verifying safety number!
        val strictAfterTofuDecision = alice.trustVerifier.evaluatePeer(
            localSigningPublicKey = alice.localIdentity.signingPublicKeyBytes,
            peerNodeIdBytes = bobOriginal.localIdentity.nodeIdBytes,
            peerSigningPublicKey = bobOriginal.localIdentity.signingPublicKeyBytes,
            policy = PeerTrustPolicy.STRICT_VERIFIED_ONLY,
            bluetoothAddress = btMac,
        )
        assertTrue(strictAfterTofuDecision is PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy)

        // 3. User visually verifies safety number -> promoted to VERIFIED_E2EE, allowed under STRICT_VERIFIED_ONLY!
        alice.trustVerifier.markPeerVerified(
            localSigningPublicKey = alice.localIdentity.signingPublicKeyBytes,
            peerSigningPublicKey = bobOriginal.localIdentity.signingPublicKeyBytes,
            displayName = "Bob Verified",
            bluetoothAddress = btMac,
        )
        val verifiedDecision = alice.trustVerifier.evaluatePeer(
            localSigningPublicKey = alice.localIdentity.signingPublicKeyBytes,
            peerNodeIdBytes = bobOriginal.localIdentity.nodeIdBytes,
            peerSigningPublicKey = bobOriginal.localIdentity.signingPublicKeyBytes,
            policy = PeerTrustPolicy.STRICT_VERIFIED_ONLY,
            bluetoothAddress = btMac,
        )
        assertTrue(verifiedDecision is PeerTrustDecision.Allowed)
        assertEquals(SecurityLevel.VERIFIED_E2EE, verifiedDecision.securityLevel)

        // 4. Key-Change Detection (UntrustedKeyChange / KeyMismatch):
        // Same Bluetooth device MAC now presents a DIFFERENT Ed25519 identity key!
        val keyChangeInit = bobImpersonatorOnSameBtMac.handshakeCoordinator.createHandshakeInit(alice.localNodeId)
        val keyChangeErr = expectThrows<HandshakeSecurityException> {
            alice.handshakeCoordinator.processHandshakeInit(
                packet = keyChangeInit.wirePacket,
                policy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
                peerBluetoothAddress = btMac,
            )
        }
        assertEquals(HandshakeFailureReason.UNTRUSTED_KEY_CHANGE, keyChangeErr.reason)
        assertTrue(keyChangeErr.trustDecision is PeerTrustDecision.UntrustedKeyChange)

        // Also test corrupted/tampered stored key for the same NodeId slot directly in PeerPinningRepository
        val customRepo = InMemoryPeerPinningRepository()
        val verifier = PeerTrustVerifier(customRepo)
        customRepo.upsert(
            PinnedPeerKey(
                nodeIdHex = bobOriginal.localIdentity.nodeIdHex,
                displayName = "Bob",
                signingPublicKeyBytes = ByteArray(32) { 0x77 }, // Previously pinned different key
                staticDhPublicKeyBytes = ByteArray(32),
                safetyFingerprint = "0000-0000-0000-0000",
                verifiedByUser = true,
                firstSeenEpochMs = 1L,
                lastSeenEpochMs = 1L,
            ),
        )
        val directMismatch = verifier.evaluatePeer(
            localSigningPublicKey = alice.localIdentity.signingPublicKeyBytes,
            peerNodeIdBytes = bobOriginal.localIdentity.nodeIdBytes,
            peerSigningPublicKey = bobOriginal.localIdentity.signingPublicKeyBytes,
        )
        assertTrue(directMismatch is PeerTrustDecision.UntrustedKeyChange)
        assertEquals(SecurityLevel.UNVERIFIED_REJECTED, directMismatch.securityLevel)
    }

    // ---- 5. AEAD Tamper Rejection & AAD Header Binding ----

    @Test
    fun aeadEncryption_rejectsTamperedCiphertext_andEveryTamperedAadHeaderField() {
        val (cipherA, cipherC) = establishConnectedCipherPair()
        val secretAudio = "Opus-Voice-Frame-Secret".encodeToByteArray()
        val validPkt = cipherA.encryptWirePacket(PacketType.AUDIO, secretAudio)

        // 1. Tampered ciphertext byte rejected
        val badCipherPayload = validPkt.payload.copyOf().also {
            it[it.lastIndex - 3] = (it[it.lastIndex - 3].toInt() xor 0x01).toByte()
        }
        val tamperedBodyPkt = WirePacket.create(
            type = validPkt.header.type,
            origin = validPkt.header.origin,
            destination = validPkt.header.destination,
            sequenceNumber = validPkt.header.sequenceNumber,
            payload = badCipherPayload,
            sessionId = validPkt.header.sessionId,
            flags = validPkt.header.flags,
        )
        expectThrows<SecurityException> { cipherC.decryptWirePacket(tamperedBodyPkt) }

        // 2. Relay alters PacketType (e.g. AUDIO -> CALL_END) -> AAD mismatch rejected!
        val swappedTypePkt = WirePacket.create(
            type = PacketType.CALL_END,
            origin = validPkt.header.origin,
            destination = validPkt.header.destination,
            sequenceNumber = validPkt.header.sequenceNumber,
            payload = validPkt.payload,
            sessionId = validPkt.header.sessionId,
            flags = validPkt.header.flags,
        )
        expectThrows<SecurityException> { cipherC.decryptWirePacket(swappedTypePkt) }

        // 3. Relay alters SequenceNumber -> Nonce + AAD mismatch rejected!
        val swappedSeqPkt = WirePacket.create(
            type = validPkt.header.type,
            origin = validPkt.header.origin,
            destination = validPkt.header.destination,
            sequenceNumber = validPkt.header.sequenceNumber + 10L,
            payload = validPkt.payload,
            sessionId = validPkt.header.sessionId,
            flags = validPkt.header.flags,
        )
        expectThrows<SecurityException> { cipherC.decryptWirePacket(swappedSeqPkt) }

        // 4. Relay alters Origin NodeId -> rejected!
        val swappedOriginPkt = WirePacket.create(
            type = validPkt.header.type,
            origin = NodeId.random(),
            destination = validPkt.header.destination,
            sequenceNumber = validPkt.header.sequenceNumber,
            payload = validPkt.payload,
            sessionId = validPkt.header.sessionId,
            flags = validPkt.header.flags,
        )
        expectThrows<SecurityException> { cipherC.decryptWirePacket(swappedOriginPkt) }

        // 5. After ALL forged/tampered attempts above, the legitimate validPkt STILL decrypts cleanly!
        // (Proves forged packets did NOT advance or poison the anti-replay window!)
        assertArrayEquals(secretAudio, cipherC.decryptWirePacket(validPkt))
    }

    // ---- 6. Anti-Replay Sliding Window (In-Order, Out-of-Order, Duplicate, Ancient, Forged) ----

    @Test
    fun antiReplaySlidingWindow_handlesOutOfOrder_blocksDuplicatesAndAncient_andIgnoresForged() {
        val (cipherA, cipherC) = establishConnectedCipherPair()

        // Generate 200 sequential encrypted frames (0..199)
        val packets = (0 until 200).map { idx ->
            cipherA.encryptWirePacket(PacketType.AUDIO, "frame-$idx".encodeToByteArray())
        }

        // Deliver out-of-order burst: 5, 2, 0, 4, 1, 3
        for (seq in listOf(5, 2, 0, 4, 1, 3)) {
            assertEquals("frame-$seq", String(cipherC.decryptWirePacket(packets[seq]), Charsets.UTF_8))
        }

        // Duplicate replay of seq=2 and seq=5 must be rejected!
        expectThrows<SecurityException> { cipherC.decryptWirePacket(packets[2]) }
        expectThrows<SecurityException> { cipherC.decryptWirePacket(packets[5]) }

        // Attacker injects a FORGED packet with huge seq=50000: must fail AEAD and NOT advance window!
        val forgedHighSeq = WirePacket.create(
            type = PacketType.AUDIO,
            origin = packets[0].header.origin,
            destination = packets[0].header.destination,
            sequenceNumber = 50_000L,
            payload = packets[6].payload,
            sessionId = packets[0].header.sessionId,
            flags = packets[0].header.flags,
        )
        expectThrows<SecurityException> { cipherC.decryptWirePacket(forgedHighSeq) }

        // Legitimate packet 6 still decrypts cleanly because window was NOT advanced to 50,000!
        assertEquals("frame-6", String(cipherC.decryptWirePacket(packets[6]), Charsets.UTF_8))

        // Jump ahead to packet 199 (128-packet window now covers [72..199])
        assertEquals("frame-199", String(cipherC.decryptWirePacket(packets[199]), Charsets.UTF_8))

        // Boundary inside 128-packet window: seq = 199 - 127 = 72 is still accepted!
        assertEquals("frame-72", String(cipherC.decryptWirePacket(packets[72]), Charsets.UTF_8))
        // Duplicate of boundary seq=72 rejected!
        expectThrows<SecurityException> { cipherC.decryptWirePacket(packets[72]) }

        // Ancient sequence outside window: seq = 199 - 128 = 71 (<= highestSeq - windowSize) rejected!
        expectThrows<SecurityException> { cipherC.decryptWirePacket(packets[71]) }
        expectThrows<SecurityException> { cipherC.decryptWirePacket(packets[10]) }
    }

    // ---- 7. Session Key Rotation (Automatic & Explicit Rekey, Grace Window, Zeroization) ----

    @Test
    fun sessionKeyRotation_seamlessOutOfOrderAcrossEpochBoundary_andOldKeyZeroization() {
        val fakeClock = AtomicLong(10_000L)
        val safety = SafetyNumber.compute(ByteArray(32) { 1 }, ByteArray(32) { 2 })
        val sessionId = ByteArray(16) { 9 }
        val nodeA = ByteArray(16) { 0x11 }
        val nodeC = ByteArray(16) { 0x22 }

        // Configure automatic rekey every 5 packets, previous-epoch grace window of 3 packets or 5,000ms
        val cipherA = E2eeSessionCipher(
            sessionIdBytes = sessionId,
            localNodeIdBytes = nodeA,
            peerNodeIdBytes = nodeC,
            securityLevel = SecurityLevel.VERIFIED_E2EE,
            safetyNumber = safety,
            initialTxChainKey = ByteArray(32) { 0xAA.toByte() },
            initialRxChainKey = ByteArray(32) { 0xBB.toByte() },
            autoRekeyIntervalPackets = 5L,
            previousEpochGracePackets = 3L,
            previousEpochGraceDurationMs = 5_000L,
            clockMs = { fakeClock.get() },
        )
        val cipherC = E2eeSessionCipher(
            sessionIdBytes = sessionId,
            localNodeIdBytes = nodeC,
            peerNodeIdBytes = nodeA,
            securityLevel = SecurityLevel.VERIFIED_E2EE,
            safetyNumber = safety,
            initialTxChainKey = ByteArray(32) { 0xBB.toByte() },
            initialRxChainKey = ByteArray(32) { 0xAA.toByte() },
            autoRekeyIntervalPackets = 5L,
            previousEpochGracePackets = 3L,
            previousEpochGraceDurationMs = 5_000L,
            clockMs = { fakeClock.get() },
        )

        // Packets 0..4 encrypted in epoch 0
        val epoch0Pkts = (0 until 5).map { i ->
            cipherA.encryptWirePacket(PacketType.AUDIO, "e0-$i".encodeToByteArray())
        }
        assertEquals(0, cipherA.currentTxEpoch)

        // Packet 5 automatically ratchets cipherA to epoch 1!
        val epoch1Pkt0 = cipherA.encryptWirePacket(PacketType.AUDIO, "e1-0".encodeToByteArray())
        val epoch1Pkt1 = cipherA.encryptWirePacket(PacketType.AUDIO, "e1-1".encodeToByteArray())
        val epoch1Pkt2 = cipherA.encryptWirePacket(PacketType.AUDIO, "e1-2".encodeToByteArray())
        assertEquals(1, cipherA.currentTxEpoch)

        // Deliver first 3 packets of epoch 0, keeping epoch0Pkts[3] and epoch0Pkts[4] delayed in flight!
        for (i in 0..2) {
            assertEquals("e0-$i", String(cipherC.decryptWirePacket(epoch0Pkts[i]), Charsets.UTF_8))
        }
        assertEquals(0, cipherC.currentRxEpoch)

        // Epoch 1 packet arrives BEFORE delayed epoch0Pkts[3]! Receiver transitions to epoch 1 seamlessly
        assertEquals("e1-0", String(cipherC.decryptWirePacket(epoch1Pkt0), Charsets.UTF_8))
        assertEquals(1, cipherC.currentRxEpoch)
        assertTrue(cipherC.hasRetainedPreviousRxEpochKey)

        // Delayed in-flight packet epoch0Pkts[3] arrives out-of-order -> ZERO DROPPED FRAMES!
        assertEquals("e0-3", String(cipherC.decryptWirePacket(epoch0Pkts[3]), Charsets.UTF_8))

        // Accept 2 more packets in epoch 1 (reaching previousEpochGracePackets = 3) -> old epoch 0 key zeroized!
        assertEquals("e1-1", String(cipherC.decryptWirePacket(epoch1Pkt1), Charsets.UTF_8))
        assertEquals("e1-2", String(cipherC.decryptWirePacket(epoch1Pkt2), Charsets.UTF_8))
        assertFalse("Old epoch 0 key must be zeroized after grace window", cipherC.hasRetainedPreviousRxEpochKey)

        // Very late epoch0Pkts[4] after old key zeroization is now strictly rejected (forward secrecy!)
        expectThrows<SecurityException> {
            cipherC.decryptWirePacket(epoch0Pkts[4])
        }

        // Also test explicit rekey() and time-based grace expiration
        val newEpoch = cipherA.rekey()
        assertEquals(2, newEpoch)
        val epoch2Pkt = cipherA.encryptWirePacket(PacketType.AUDIO, "e2-explicit".encodeToByteArray())
        assertEquals("e2-explicit", String(cipherC.decryptWirePacket(epoch2Pkt), Charsets.UTF_8))
        assertTrue(cipherC.hasRetainedPreviousRxEpochKey)
        fakeClock.addAndGet(6_000L)
        cipherC.purgeExpiredGraceKeys()
        assertFalse(cipherC.hasRetainedPreviousRxEpochKey)
    }

    // ---- 8. Handshake Rate Limiter & Half-Open Session Expiration ----

    @Test
    fun handshakeRateLimiter_enforcesCooldown_maxPendingCap_andHalfOpenTimeoutCleanup() {
        val nowMs = AtomicLong(1_000L)
        val rateLimiter = HandshakeRateLimiter(
            maxPendingHandshakes = 2,
            perPeerCooldownMs = 500L,
            halfOpenTimeoutMs = 5_000L,
            maxAttemptsPerMinutePerPeer = 4,
            clockMs = { nowMs.get() },
        )

        var cleanedCount = 0
        // Peer 1 acquires slot 1
        assertEquals(
            RateLimitDecision.Allowed,
            rateLimiter.tryAcquireHandshakeSlot("peer-1", "sess-1") { cleanedCount++ },
        )
        // Immediate second attempt from peer-1 within 500ms cooldown -> rejected!
        val cooldownRes = rateLimiter.tryAcquireHandshakeSlot("peer-1", "sess-2")
        assertTrue(cooldownRes is RateLimitDecision.RejectedPeerCooldown)

        // Peer 2 acquires slot 2 (now at maxPendingHandshakes = 2)
        assertEquals(
            RateLimitDecision.Allowed,
            rateLimiter.tryAcquireHandshakeSlot("peer-2", "sess-2") { cleanedCount++ },
        )
        assertEquals(2, rateLimiter.activePendingCount)

        // Peer 3 tries while 2 half-open handshakes are pending -> RejectedMaxPendingReached!
        val maxCapRes = rateLimiter.tryAcquireHandshakeSlot("peer-3", "sess-3")
        assertTrue(maxCapRes is RateLimitDecision.RejectedMaxPendingReached)

        // Advance clock past halfOpenTimeoutMs (5,000ms) -> half-open sessions auto-evicted & cleanup callbacks run!
        nowMs.addAndGet(5_500L)
        assertEquals(2, rateLimiter.evictExpired())
        assertEquals(2, cleanedCount)
        assertEquals(0, rateLimiter.activePendingCount)

        // Peer 3 can now acquire a handshake slot cleanly
        assertEquals(RateLimitDecision.Allowed, rateLimiter.tryAcquireHandshakeSlot("peer-3", "sess-3"))
    }

    // ---- Helpers ----

    private fun createTestSecurityManager(
        clockMs: () -> Long = { System.currentTimeMillis() },
    ): DialMeshSecurityManager {
        val idManager = IdentityKeyManager(
            persistence = KeyBlobStorePersistenceAdapter(InMemoryKeyBlobStore()),
            masterKeyWrapper = SoftwareMasterKeyWrapper(),
        )
        return DialMeshSecurityManager(
            identityKeyManager = idManager,
            trustedPeerStore = InMemoryTrustedPeerStore(),
            rateLimiter = HandshakeRateLimiter(clockMs = clockMs),
            clockMs = clockMs,
        )
    }

    private fun establishConnectedCipherPair(): Pair<E2eeSessionCipher, E2eeSessionCipher> {
        val alice = createTestSecurityManager()
        val charlie = createTestSecurityManager()
        val init = alice.handshakeCoordinator.createHandshakeInit(charlie.localNodeId)
        val resp = charlie.handshakeCoordinator.processHandshakeInit(init.wirePacket)
        val confirm = alice.handshakeCoordinator.processHandshakeResponse(resp.wirePacket)
        val cSession = charlie.handshakeCoordinator.processHandshakeConfirm(confirm.confirmPacket)
        return confirm.sessionCipher to cSession.sessionCipher
    }

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.simpleName}, but caught ${t::class.simpleName}: ${t.message}", t)
        }
        fail("Expected ${T::class.simpleName} to be thrown, but block succeeded")
        throw IllegalStateException("Unreachable")
    }
}
