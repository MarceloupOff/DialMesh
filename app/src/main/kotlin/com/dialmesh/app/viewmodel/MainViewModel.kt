package com.dialmesh.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dialmesh.app.di.DialMeshContainer
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.model.RuntimePermissionsUiState
import com.dialmesh.app.model.SafetyVerificationDialogState
import com.dialmesh.audio.ModemPhase
import com.dialmesh.bluetooth.BluetoothManagerState
import com.dialmesh.bluetooth.PeerLinkState
import com.dialmesh.call.CallPhase
import com.dialmesh.call.CallUiState
import com.dialmesh.protocol.NodeId
import com.dialmesh.routing.RoutingTableSnapshot
import com.dialmesh.security.PeerTrustVerifier
import com.dialmesh.security.SafetyNumber
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.TrustedPeerRecord
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    private val container: DialMeshContainer,
) : ViewModel() {

    private data class LocalNavSlice(
        val currentScreen: DialMeshScreen = DialMeshScreen.HOME,
        val selectedDialKey: String? = null,
        val permissions: RuntimePermissionsUiState = RuntimePermissionsUiState(),
        val safetyDialog: SafetyVerificationDialogState? = null,
        val bannerMessage: String? = null,
        val previewPlaying: Boolean = false,
    )

    private val navSlice = MutableStateFlow(LocalNavSlice())
    private var previewJob: Job? = null
    private var bannerClearJob: Job? = null

    private val localIdentity = container.securityManager.localIdentity
    private val localNodeIdHex = localIdentity.nodeIdHex
    private val localShortId = container.securityManager.localNodeId.shortId()
    private val localSelfFingerprint = SafetyNumber.compute(
        localIdentity.signingPublicKeyBytes,
        localIdentity.signingPublicKeyBytes,
    ).shortHexFingerprint

    private val networkBundleFlow = combine(
        container.connectionManager.state,
        container.meshRouter.routingTable,
        container.relayEngine.state,
        container.trustedPeerStore.peers,
    ) { btState, routingSnap, relaySnap, trustedMap ->
        NetworkBundle(btState, routingSnap, relaySnap, trustedMap)
    }

    private val systemBundleFlow = combine(
        container.callController.uiState,
        container.settingsRepository.settings,
        container.diagnostics.snapshot,
        container.logger.entries,
    ) { callSnap, settings, diagSnap, logs ->
        SystemBundle(callSnap, settings, diagSnap, logs)
    }

    val uiState: StateFlow<AppUiState> = combine(
        navSlice,
        networkBundleFlow,
        systemBundleFlow,
    ) { local, net, sys ->
        val peerItems = mergePeers(
            btState = net.btState,
            routing = net.routing,
            trustedMap = net.trustedPeers,
        )
        val mappedCall = mapCallUiState(sys.callState, net.trustedPeers)

        AppUiState(
            currentScreen = local.currentScreen,
            localDisplayName = sys.settings.displayName,
            localNodeIdHex = localNodeIdHex,
            localShortNodeId = localShortId,
            localIdentityFingerprint = localSelfFingerprint,
            adapterState = net.btState.adapterState,
            isBluetoothSupported = container.transport.isSupported,
            isRfcommServerListening = net.btState.isListeningServer,
            isDiscoveringBluetooth = net.btState.isDiscovering,
            permissions = local.permissions,
            peers = peerItems,
            selectedDialTargetKey = local.selectedDialKey ?: peerItems.firstOrNull()?.key,
            callUi = mappedCall,
            relayState = net.relayState,
            diagnosticsSnapshot = sys.diagnostics,
            recentLogs = sys.logs,
            settings = sys.settings,
            trustedPeers = net.trustedPeers.values.sortedByDescending { it.lastSeenEpochMs },
            safetyDialog = local.safetyDialog,
            transientBannerMessage = local.bannerMessage,
            isModemPreviewPlaying = local.previewPlaying,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppUiState(
            localDisplayName = container.settingsRepository.settings.value.displayName,
            localNodeIdHex = localNodeIdHex,
            localShortNodeId = localShortId,
            localIdentityFingerprint = localSelfFingerprint,
            isBluetoothSupported = container.transport.isSupported,
            settings = container.settingsRepository.settings.value,
        ),
    )

    fun navigateTo(screen: DialMeshScreen) {
        if (screen == DialMeshScreen.DIAGNOSTICS) {
            container.diagnostics.refreshUptime()
        }
        navSlice.value = navSlice.value.copy(currentScreen = screen)
    }

    fun updateRuntimePermissions(snapshot: RuntimePermissionsUiState) {
        navSlice.value = navSlice.value.copy(permissions = snapshot)
        if (snapshot.bluetoothConnectGranted) {
            container.ensureRfcommServerAndBondedRefresh()
        }
    }

    fun selectDialTarget(peerKey: String) {
        navSlice.value = navSlice.value.copy(selectedDialKey = peerKey)
    }

    fun startBluetoothDiscovery() {
        container.ensureRfcommServerAndBondedRefresh()
        val ok = container.connectionManager.startBoundedDiscovery()
        if (!ok) {
            postBanner("Impossible de lancer le scan Bluetooth (vérifiez la radio et les permissions).")
        }
    }

    fun stopBluetoothDiscovery() {
        container.connectionManager.stopDiscovery()
    }

    fun refreshBondedDevices() {
        container.connectionManager.refreshBondedDevices()
        postBanner("Liste des appareils Bluetooth appairés actualisée.")
    }

    fun connectRfcommToPeer(peer: PeerListItemUi) {
        val address = peer.bluetoothAddress ?: run {
            postBanner("Adresse Bluetooth inconnue pour ce noeud.")
            return
        }
        viewModelScope.launch {
            postBanner("Connexion RFCOMM vers ${peer.displayName}…")
            val result = container.connectionManager.connectToAddress(address)
            result.fold(
                onSuccess = { info ->
                    postBanner("Connecté en RFCOMM à ${info.displayName} (${info.nodeId.shortId()}).")
                },
                onFailure = { err ->
                    postBanner("Échec de liaison RFCOMM : ${err.message ?: "hors de portée"}")
                },
            )
        }
    }

    fun disconnectRfcommFromPeer(peer: PeerListItemUi) {
        val hex = peer.nodeIdHex ?: return
        runCatching { NodeId.fromHex(hex) }.onSuccess { id ->
            container.connectionManager.disconnectPeer(id, "Déconnecté par l'utilisateur")
            postBanner("Liaison RFCOMM fermée avec ${peer.displayName}.")
        }
    }

    /**
     * Places an outgoing E2EE voice call. If the peer was discovered/paired via Bluetooth Classic
     * and has not yet completed an RFCOMM `HELLO` exchange (`nodeIdHex == null`), establishes the
     * RFCOMM `HELLO` link first to learn the peer's verified `NodeId`, then initiates E2EE dialing!
     */
    fun startCallToPeer(peer: PeerListItemUi) {
        stopModemPreview()
        navigateTo(DialMeshScreen.CALL)

        val knownHex = peer.nodeIdHex
        if (knownHex != null) {
            val targetId = runCatching { NodeId.fromHex(knownHex) }.getOrNull()
            if (targetId != null) {
                val started = container.callController.startOutgoingCall(
                    targetNodeId = targetId,
                    bluetoothAddress = peer.bluetoothAddress,
                    peerDisplayNameHint = peer.displayName,
                )
                if (!started) {
                    postBanner("Impossible de démarrer l'appel (session déjà active ou permission micro manquante).")
                }
                return
            }
        }

        val btAddress = peer.bluetoothAddress
        if (btAddress.isNullOrBlank()) {
            postBanner("Identifiant du correspondant introuvable.")
            return
        }

        viewModelScope.launch {
            postBanner("Ouverture du canal RFCOMM avec ${peer.displayName}…")
            val connected = container.connectionManager.connectToAddress(btAddress)
            connected.fold(
                onSuccess = { peerInfo ->
                    val started = container.callController.startOutgoingCall(
                        targetNodeId = peerInfo.nodeId,
                        bluetoothAddress = peerInfo.bluetoothAddress,
                        peerDisplayNameHint = peerInfo.displayName,
                    )
                    if (!started) {
                        postBanner("Impossible de lancer l'appel chiffré vers ${peerInfo.displayName}.")
                    }
                },
                onFailure = { err ->
                    postBanner("Échec de connexion RFCOMM avant appel : ${err.message ?: "appareil injoignable"}")
                },
            )
        }
    }

    fun acceptIncomingCall() {
        stopModemPreview()
        val ok = container.callController.acceptIncomingCall()
        if (ok) {
            navigateTo(DialMeshScreen.CALL)
        } else {
            postBanner("Impossible d'accepter l'appel (vérifiez la permission microphone).")
        }
    }

    fun rejectIncomingCall() {
        container.callController.rejectIncomingCall("Refusé par l'utilisateur")
    }

    fun hangUpCall() {
        container.callController.hangUp()
    }

    fun toggleMicMute() {
        val current = container.callController.uiState.value.isMicMuted
        container.callController.setMicMuted(!current)
    }

    fun toggleSpeakerphone() {
        val current = container.callController.uiState.value.isSpeakerphoneEnabled
        container.callController.setSpeakerphoneEnabled(!current)
    }

    fun openSafetyVerificationForCurrentCall() {
        val callSnap = container.callController.uiState.value
        val safety = callSnap.safetyNumber ?: return
        val peerId = callSnap.peerNodeId ?: return
        navSlice.value = navSlice.value.copy(
            safetyDialog = SafetyVerificationDialogState(
                peerDisplayName = callSnap.peerDisplayName.ifBlank { peerId.shortId() },
                nodeIdHex = peerId.toHex(),
                shortFingerprint = safety.shortHexFingerprint,
                numericCode60 = safety.numericCode,
                isCurrentlyVerified = callSnap.isPeerVerifiedByUser,
            )
        )
    }

    fun openSafetyVerificationForPeer(peer: PeerListItemUi) {
        val hex = peer.nodeIdHex ?: return
        val record = container.trustedPeerStore.peers.value[hex.lowercase()] ?: return
        val peerPubBytes = runCatching {
            PeerTrustVerifier.decodeBase64(record.signingPublicKeyBase64)
        }.getOrNull() ?: return
        val safety = container.securityManager.computeSafetyNumber(peerPubBytes)

        navSlice.value = navSlice.value.copy(
            safetyDialog = SafetyVerificationDialogState(
                peerDisplayName = record.displayName.ifBlank { peer.displayName },
                nodeIdHex = record.nodeIdHex,
                shortFingerprint = safety.shortHexFingerprint,
                numericCode60 = safety.numericCode,
                isCurrentlyVerified = record.verifiedByUser,
            )
        )
    }

    fun dismissSafetyDialog() {
        navSlice.value = navSlice.value.copy(safetyDialog = null)
    }

    fun setPeerVerified(nodeIdHex: String, verified: Boolean) {
        viewModelScope.launch {
            val activeCallPeerHex = container.callController.uiState.value.peerNodeId?.toHex()
            if (verified && activeCallPeerHex.equals(nodeIdHex, ignoreCase = true)) {
                container.callController.verifyCurrentPeerSafetyNumber()
            } else {
                val record = container.trustedPeerStore.getPeer(nodeIdHex)
                if (record != null) {
                    if (verified) {
                        val pubBytes = runCatching {
                            PeerTrustVerifier.decodeBase64(record.signingPublicKeyBase64)
                        }.getOrNull()
                        if (pubBytes != null) {
                            container.securityManager.trustVerifier.markPeerVerified(
                                localSigningPublicKey = localIdentity.signingPublicKeyBytes,
                                peerSigningPublicKey = pubBytes,
                                displayName = record.displayName,
                                bluetoothAddress = record.bluetoothAddress,
                            )
                        } else {
                            container.trustedPeerStore.setPeerVerified(nodeIdHex, true)
                        }
                    } else {
                        container.securityManager.trustVerifier.unverifyPeer(nodeIdHex)
                        container.trustedPeerStore.setPeerVerified(nodeIdHex, false)
                    }
                }
            }
            postBanner(
                if (verified) "Empreinte E2EE marquée comme vérifiée." else "Statut vérifié retiré."
            )
        }
    }

    fun setRelayModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                container.ensureRfcommServerAndBondedRefresh()
                container.settingsRepository.updateRelayModeEnabled(true)
                postBanner("Mode Relais Bluetooth activé (flux chiffrés opaques uniquement).")
            } else {
                container.relayEngine.stopRelayImmediately()
                postBanner("Mode Relais Bluetooth désactivé.")
            }
        }
    }

    fun stopRelayImmediately() {
        viewModelScope.launch {
            container.relayEngine.stopRelayImmediately()
            postBanner("Arrêt d'urgence exécuté : le Mode Relais est coupé.")
        }
    }

    fun buildDiagnosticReport(): String = container.diagnostics.exportDiagnosticReport()

    fun clearDiagnosticLogs() {
        container.logger.clear()
        postBanner("Journal technique effacé.")
    }

    fun updateDisplayName(newName: String) {
        viewModelScope.launch {
            container.settingsRepository.updateDisplayName(newName)
            postBanner("Nom du noeud mis à jour.")
        }
    }

    fun updateModemSoundEnabled(enabled: Boolean) {
        if (!enabled) stopModemPreview()
        viewModelScope.launch {
            container.settingsRepository.updateModemSoundEnabled(enabled)
        }
    }

    fun updateModemVolume(volume: Float) {
        container.previewModemPlayer.setVolume(volume)
        viewModelScope.launch {
            container.settingsRepository.updateModemVolume(volume)
        }
    }

    /**
     * Plays a clearly labeled local-only 56K synthesizer preview sequence in Settings
     * (`OFF_HOOK_DIAL_TONE` -> `HANDSHAKE_ANSAM` -> `TRAINING_SCRAMBLER`) without faking `SYNC_CONFIRM`.
     */
    fun startModemPreview() {
        if (container.callController.uiState.value.isCallInProgress) {
            postBanner("Aperçu sonore indisponible pendant un appel actif.")
            return
        }
        stopModemPreview()
        previewJob = viewModelScope.launch {
            navSlice.value = navSlice.value.copy(previewPlaying = true)
            try {
                val seed = localIdentity.nodeIdHex.hashCode()
                val phases = listOf(
                    ModemPhase.OFF_HOOK_DIAL_TONE,
                    ModemPhase.HANDSHAKE_ANSAM,
                    ModemPhase.TRAINING_SCRAMBLER,
                )
                for (phase in phases) {
                    container.previewModemPlayer.playPhase(phase, peerSeed = seed)
                    delay(phase.nominalDurationMs.toLong() + 80L)
                }
            } finally {
                container.previewModemPlayer.cancelCurrentPlayback()
                navSlice.value = navSlice.value.copy(previewPlaying = false)
            }
        }
    }

    fun stopModemPreview() {
        previewJob?.cancel()
        previewJob = null
        container.previewModemPlayer.cancelCurrentPlayback()
        navSlice.value = navSlice.value.copy(previewPlaying = false)
    }

    fun updateAudioQuality(profile: AudioQualityProfile) {
        viewModelScope.launch {
            container.settingsRepository.updateAudioQuality(profile)
        }
    }

    fun updateMaxRelayConnections(maxConnections: Int) {
        viewModelScope.launch {
            container.settingsRepository.updateMaxRelayConnections(maxConnections)
        }
    }

    fun updatePrivacyPolicy(policy: PrivacyAuthPolicy) {
        viewModelScope.launch {
            container.settingsRepository.updatePrivacyPolicy(policy)
        }
    }

    fun removeTrustedPeer(nodeIdHex: String) {
        viewModelScope.launch {
            container.trustedPeerStore.removePeer(nodeIdHex)
            postBanner("Pair supprimé du trousseau local.")
        }
    }

    fun updatePersistentNotifications(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updatePersistentNotificationsEnabled(enabled)
        }
    }

    fun updateVerboseDiagnostics(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateVerboseDiagnosticsEnabled(enabled)
        }
    }

    fun resetSettingsToDefaults() {
        stopModemPreview()
        viewModelScope.launch {
            container.settingsRepository.resetToDefaults()
            postBanner("Paramètres réinitialisés aux valeurs par défaut.")
        }
    }

    fun postBanner(message: String) {
        bannerClearJob?.cancel()
        navSlice.value = navSlice.value.copy(bannerMessage = message)
        bannerClearJob = viewModelScope.launch {
            delay(4_000L)
            if (navSlice.value.bannerMessage == message) {
                navSlice.value = navSlice.value.copy(bannerMessage = null)
            }
        }
    }

    private fun mergePeers(
        btState: BluetoothManagerState,
        routing: RoutingTableSnapshot,
        trustedMap: Map<String, TrustedPeerRecord>,
    ): List<PeerListItemUi> {
        val itemsByKey = LinkedHashMap<String, PeerListItemUi>()
        val claimedAddresses = HashSet<String>()

        // 1. Direct confirmed RFCOMM neighbors
        for ((nodeId, conn) in btState.connectedPeers) {
            val hex = nodeId.toHex()
            val trusted = trustedMap[hex.lowercase()]
            val route = routing.activeRoutes[nodeId]
            claimedAddresses.add(conn.bluetoothAddress.uppercase())

            itemsByKey["node:$hex"] = PeerListItemUi(
                key = "node:$hex",
                displayName = conn.displayName.ifBlank { trusted?.displayName ?: "Noeud ${nodeId.shortId()}" },
                nodeIdHex = hex,
                shortNodeId = nodeId.shortId(),
                bluetoothAddress = conn.bluetoothAddress,
                connectivity = PeerConnectivityBadge.DIRECT_CONNECTED,
                isRelayCapable = conn.relayAvailable,
                hopCount = 1,
                rttMs = conn.rttMs,
                packetLossPercent = conn.packetLossRatio * 100.0,
                routeScore = route?.score,
                routeSummary = "Liaison directe RFCOMM (${conn.bluetoothAddress})",
                rssiDbm = btState.discoveredDevices[conn.bluetoothAddress]?.rssiDbm,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerifiedE2ee = trusted?.verifiedByUser == true,
            )
        }

        // 2. Multi-hop mesh destinations learned via MeshRouter (not currently 1-hop direct)
        for ((destId, route) in routing.activeRoutes) {
            val hex = destId.toHex()
            if (itemsByKey.containsKey("node:$hex") || destId == container.securityManager.localNodeId) {
                continue
            }
            val trusted = trustedMap[hex.lowercase()]
            trusted?.bluetoothAddress?.let { claimedAddresses.add(it.uppercase()) }
            val pathLabels = (listOf("VOUS") + route.path.map { it.shortId() }).joinToString(" -> ")

            itemsByKey["node:$hex"] = PeerListItemUi(
                key = "node:$hex",
                displayName = trusted?.displayName?.ifBlank { null } ?: "Noeud ${destId.shortId()}",
                nodeIdHex = hex,
                shortNodeId = destId.shortId(),
                bluetoothAddress = trusted?.bluetoothAddress,
                connectivity = if (route.isDirect) {
                    PeerConnectivityBadge.DIRECT_CONNECTED
                } else {
                    PeerConnectivityBadge.REACHABLE_VIA_RELAY
                },
                isRelayCapable = false,
                hopCount = route.hopCount,
                rttMs = route.estimatedRttMs,
                packetLossPercent = route.packetLossRatio * 100.0,
                routeScore = route.score,
                routeSummary = "Itinéraire : $pathLabels",
                rssiDbm = null,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerifiedE2ee = trusted?.verifiedByUser == true,
            )
        }

        // 3. Discovered & Paired Bluetooth Classic devices not yet holding an active NodeId session
        val allBtDevices = LinkedHashMap<String, com.dialmesh.bluetooth.BluetoothDeviceInfo>()
        for (b in btState.bondedDevices) {
            allBtDevices[b.address.uppercase()] = b
        }
        for ((_, d) in btState.discoveredDevices) {
            val keyAddr = d.address.uppercase()
            val prev = allBtDevices[keyAddr]
            allBtDevices[keyAddr] = if (prev != null && d.name.isNullOrBlank()) {
                d.copy(name = prev.name, bondState = prev.bondState)
            } else {
                d
            }
        }

        for ((upperAddr, dev) in allBtDevices) {
            if (claimedAddresses.contains(upperAddr)) continue
            val pending = btState.pendingConnectionStates[dev.address]
            val pinnedForAddr = trustedMap.values.firstOrNull {
                it.bluetoothAddress?.equals(dev.address, ignoreCase = true) == true
            }

            val badge = when {
                pending == PeerLinkState.CONNECTING_SOCKET ||
                    pending == PeerLinkState.CONFIRMING_HELLO ||
                    pending == PeerLinkState.RECONNECTING -> PeerConnectivityBadge.CONNECTING
                btState.discoveredDevices.containsKey(dev.address) -> PeerConnectivityBadge.DISCOVERED_NEARBY
                else -> PeerConnectivityBadge.PAIRED_OFFLINE
            }

            val peerNodeHex = pinnedForAddr?.nodeIdHex
            itemsByKey["bt:$upperAddr"] = PeerListItemUi(
                key = "bt:$upperAddr",
                displayName = dev.name?.takeIf { it.isNotBlank() }
                    ?: pinnedForAddr?.displayName?.takeIf { it.isNotBlank() }
                    ?: "Appareil Bluetooth (${dev.address.takeLast(5)})",
                nodeIdHex = peerNodeHex,
                shortNodeId = peerNodeHex?.take(8)?.uppercase(),
                bluetoothAddress = dev.address,
                connectivity = badge,
                isRelayCapable = false,
                hopCount = null,
                rttMs = null,
                packetLossPercent = null,
                routeScore = null,
                routeSummary = null,
                rssiDbm = dev.rssiDbm,
                safetyFingerprint = pinnedForAddr?.safetyFingerprint,
                isVerifiedE2ee = pinnedForAddr?.verifiedByUser == true,
            )
        }

        return itemsByKey.values.toList()
    }

    private fun mapCallUiState(
        raw: CallUiState,
        trustedMap: Map<String, TrustedPeerRecord>,
    ): CallScreenUiState {
        val visualPhase = when (raw.phase) {
            CallPhase.IDLE -> CallVisualPhase.IDLE
            CallPhase.CONNECTING_RFCOMM -> CallVisualPhase.CONNECTING_RFCOMM
            CallPhase.NEGOTIATING_E2EE_HANDSHAKE -> CallVisualPhase.HANDSHAKE_E2EE
            CallPhase.DIALING_OUTGOING -> CallVisualPhase.DIALING_RINGING
            CallPhase.INCOMING_RINGING -> CallVisualPhase.INCOMING_RINGING
            CallPhase.ACTIVE_CALL -> CallVisualPhase.ACTIVE_ENCRYPTED
            CallPhase.RECONNECTING -> CallVisualPhase.RECONNECTING
            CallPhase.ENDING, CallPhase.ENDED -> CallVisualPhase.ENDED_OR_FAILED
        }

        val peerHex = raw.peerNodeId?.toHex().orEmpty()
        val peerShort = raw.peerNodeId?.shortId() ?: "----"
        val trusted = if (peerHex.isNotEmpty()) trustedMap[peerHex.lowercase()] else null

        val routeLabels = if (raw.activeRoutePath.isEmpty()) {
            if (raw.peerNodeId != null) {
                listOf("VOUS", raw.peerDisplayName.ifBlank { peerShort })
            } else {
                emptyList()
            }
        } else {
            buildList {
                add("VOUS")
                raw.activeRoutePath.forEachIndexed { idx, hopId ->
                    if (idx == raw.activeRoutePath.lastIndex) {
                        add(raw.peerDisplayName.ifBlank { hopId.shortId() })
                    } else {
                        val relayName = trustedMap[hopId.toHex().lowercase()]?.displayName
                        add(relayName?.let { "RELAIS:$it" } ?: "RELAIS:${hopId.shortId()}")
                    }
                }
            }
        }

        val endReason = raw.endReason
        val detail = when {
            raw.phase == CallPhase.ENDED && endReason != null -> endReason.frenchLabel
            raw.statusDetail.isNotBlank() && raw.phase != CallPhase.IDLE -> raw.statusDetail
            else -> null
        }

        return CallScreenUiState(
            isCallActiveOrPending = raw.isCallInProgress,
            isIncomingRinging = raw.phase == CallPhase.INCOMING_RINGING,
            phase = visualPhase,
            peerDisplayName = raw.peerDisplayName.ifBlank {
                trusted?.displayName ?: if (peerHex.isNotEmpty()) "Noeud $peerShort" else "Prêt à appeler"
            },
            peerNodeIdHex = peerHex,
            peerShortId = peerShort,
            peerBluetoothAddress = raw.peerBluetoothAddress ?: trusted?.bluetoothAddress,
            securityLevel = raw.securityLevel,
            safetyFingerprint = raw.safetyNumber?.shortHexFingerprint ?: trusted?.safetyFingerprint,
            fullSafetyNumberNumeric = raw.safetyNumber?.numericCode,
            isPeerVerified = raw.isPeerVerifiedByUser || (trusted?.verifiedByUser == true),
            durationSeconds = raw.callDurationSeconds,
            bitrateBps = raw.currentBitrateBps,
            sampleRateHz = raw.audioSampleRateHz,
            estimatedLatencyMs = raw.estimatedLatencyMs,
            packetLossPercent = raw.packetLossPercent,
            jitterMs = raw.jitterMs,
            relayHopCount = raw.relayCount,
            routePathLabels = routeLabels,
            isMicMuted = raw.isMicMuted,
            isSpeakerphoneOn = raw.isSpeakerphoneEnabled,
            txMicLevelNormalized = raw.txAudioLevel.rmsNormalized,
            rxSpeakerLevelNormalized = raw.rxAudioLevel.rmsNormalized,
            statusDetailMessage = detail,
        )
    }

    private data class NetworkBundle(
        val btState: BluetoothManagerState,
        val routing: RoutingTableSnapshot,
        val relayState: com.dialmesh.relay.RelayState,
        val trustedPeers: Map<String, TrustedPeerRecord>,
    )

    private data class SystemBundle(
        val callState: CallUiState,
        val settings: com.dialmesh.storage.DialMeshSettings,
        val diagnostics: com.dialmesh.diagnostics.DiagnosticsSnapshot,
        val logs: List<com.dialmesh.diagnostics.LogEntry>,
    )

    class Factory(private val container: DialMeshContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return MainViewModel(container) as T
        }
    }
}
