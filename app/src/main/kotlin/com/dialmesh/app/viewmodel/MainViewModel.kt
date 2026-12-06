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
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.bluetooth.BluetoothDeviceMode
import com.dialmesh.bluetooth.BluetoothManagerState
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.BluetoothTransportManagerState
import com.dialmesh.bluetooth.PeerLinkState
import com.dialmesh.call.CallPhase
import com.dialmesh.call.CallUiState
import com.dialmesh.diagnostics.LogSanitizer
import com.dialmesh.protocol.NodeId
import com.dialmesh.routing.RoutingTableSnapshot
import com.dialmesh.security.PeerTrustVerifier
import com.dialmesh.security.SafetyNumber
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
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
    )

    private val navSlice = MutableStateFlow(LocalNavSlice())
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
        container.transportManager.state,
        container.meshRouter.routingTable,
        container.relayEngine.state,
        container.trustedPeerStore.peers,
    ) { btState, tmState, routingSnap, relaySnap, trustedMap ->
        NetworkBundle(btState, tmState, routingSnap, relaySnap, trustedMap)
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
            tmState = net.tmState,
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
            isBleScanning = container.transportManager.bleAdvertisingTransport.isScanning.value,
            permissions = local.permissions,
            transportManagerState = net.tmState,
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
            transportManagerState = container.transportManager.state.value,
            settings = container.settingsRepository.settings.value,
        ),
    )

    fun navigateTo(screen: DialMeshScreen) {
        when (screen) {
            DialMeshScreen.DIAGNOSTICS -> {
                container.diagnostics.refreshUptime()
                container.transportManager.refreshHardwareAndSnapshot()
            }
            DialMeshScreen.BLUETOOTH -> {
                container.transportManager.refreshHardwareAndSnapshot()
            }
            else -> Unit
        }
        navSlice.value = navSlice.value.copy(currentScreen = screen)
    }

    fun updateRuntimePermissions(snapshot: RuntimePermissionsUiState) {
        navSlice.value = navSlice.value.copy(permissions = snapshot)
        if (snapshot.bluetoothConnectGranted) {
            container.ensureBluetoothServicesStarted()
        } else {
            container.transportManager.refreshHardwareAndSnapshot()
        }
    }

    fun refreshBluetoothHardware() {
        container.transportManager.refreshHardwareAndSnapshot()
        postBanner("Capacités matérielles Bluetooth actualisées.")
    }

    fun selectDialTarget(peerKey: String) {
        navSlice.value = navSlice.value.copy(selectedDialKey = peerKey)
    }

    fun startBluetoothDiscovery() {
        container.ensureBluetoothServicesStarted()
        val ok = if (container.settingsRepository.settings.value.bleDiscoveryEnabled) {
            container.transportManager.startSmartDiscovery()
        } else {
            container.connectionManager.startBoundedDiscovery()
        }
        if (!ok) {
            postBanner("Impossible de lancer le scan Bluetooth (vérifiez la radio et les autorisations).")
        } else {
            postBanner("Scan Bluetooth Classic + BLE lancé…")
        }
    }

    fun stopBluetoothDiscovery() {
        container.transportManager.stopAllDiscovery()
    }

    fun refreshBondedDevices() {
        container.connectionManager.refreshBondedDevices()
        container.transportManager.refreshHardwareAndSnapshot()
        postBanner("Liste des appareils Bluetooth appairés actualisée.")
    }

    fun connectRfcommToPeer(peer: PeerListItemUi) {
        val address = peer.bluetoothAddress ?: run {
            postBanner("Adresse Bluetooth inconnue pour ce nœud.")
            return
        }
        val decision = container.transportManager.selectTransportForPeer(address, requireVoice = true)
        if (!decision.isVoiceReady && decision.selectedSignalingTransport == BluetoothTechnology.GATT_CLIENT) {
            val gattOk = container.transportManager.bleGattTransport.connectClient(address)
            postBanner(
                if (gattOk) {
                    "Session BLE GATT établie (signalisation uniquement — RFCOMM requis pour la voix)."
                } else {
                    decision.reason
                },
            )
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
        val hex = peer.nodeIdHex
        if (hex != null) {
            runCatching { NodeId.fromHex(hex) }.onSuccess { id ->
                container.connectionManager.disconnectPeer(id, "Déconnecté par l'utilisateur")
            }
        }
        peer.bluetoothAddress?.let { addr ->
            container.transportManager.bleGattTransport.disconnectClient(addr)
        }
        postBanner("Connexion fermée avec ${peer.displayName}.")
    }

    fun startCallToPeer(peer: PeerListItemUi) {
        if (!peer.isVoiceCapable) {
            postBanner("Appel vocal impossible : ${peer.displayName} est BLE uniquement (RFCOMM requis).")
            return
        }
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
                    postBanner("Impossible de démarrer l'appel (session active ou permission micro manquante).")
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

    fun selectAudioRoute(route: AudioRouteType) {
        container.callController.selectAudioRoute(route)
        postBanner("Sortie audio : ${route.frenchLabel}")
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
            ),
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
            ),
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
                if (verified) "Empreinte E2EE marquée comme vérifiée." else "Statut vérifié retiré.",
            )
        }
    }

    fun removeTrustedPeer(nodeIdHex: String) {
        viewModelScope.launch {
            container.trustedPeerStore.removePeer(nodeIdHex)
            postBanner("Pair retiré de la liste locale.")
        }
    }

    fun setRelayModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateRelayModeEnabled(enabled)
            if (enabled) {
                container.ensureBluetoothServicesStarted()
                postBanner("Mode relais activé avec votre consentement explicite (E2EE opaque).")
            } else {
                postBanner("Mode relais désactivé.")
            }
        }
    }

    fun stopRelayImmediately() {
        viewModelScope.launch {
            container.relayEngine.stopRelayImmediately()
            postBanner("Relais arrêté immédiatement — voisins notifiés.")
        }
    }

    fun updateDisplayName(name: String) {
        viewModelScope.launch {
            container.settingsRepository.updateDisplayName(name)
            postBanner("Nom du nœud mis à jour.")
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            container.settingsRepository.updateThemeMode(mode)
        }
    }

    fun updateHapticFeedbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateHapticFeedbackEnabled(enabled)
        }
    }

    fun updateSoundNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateSoundNotificationsEnabled(enabled)
        }
    }

    fun updateBleDiscoveryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateBleDiscoveryEnabled(enabled)
        }
    }

    fun updateAudioQuality(profile: AudioQualityProfile) {
        viewModelScope.launch {
            container.settingsRepository.updateAudioQuality(profile)
            postBanner("Qualité Opus : ${profile.targetBitrateBps / 1000} kbps.")
        }
    }

    fun updateMaxRelayConnections(max: Int) {
        viewModelScope.launch {
            container.settingsRepository.updateMaxRelayConnections(max)
        }
    }

    fun updatePrivacyPolicy(policy: PrivacyAuthPolicy) {
        viewModelScope.launch {
            container.settingsRepository.updatePrivacyPolicy(policy)
        }
    }

    fun updatePersistentNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updatePersistentNotificationsEnabled(enabled)
        }
    }

    fun updateVerboseDiagnosticsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateVerboseDiagnosticsEnabled(enabled)
        }
    }

    fun resetSettingsToDefaults() {
        viewModelScope.launch {
            container.settingsRepository.resetToDefaults()
            postBanner("Paramètres réinitialisés (Mode relais OFF, Silencieux par défaut).")
        }
    }

    fun clearDiagnosticLogs() {
        container.logger.clear()
        postBanner("Journal technique effacé.")
    }

    fun buildSanitizedDiagnosticReport(): String {
        container.diagnostics.refreshUptime()
        val tm = container.transportManager.refreshHardwareAndSnapshot()
        val hw = tm.hardwareProfile
        val baseReport = container.diagnostics.exportDiagnosticReport()
        val raw = buildString {
            appendLine("=== DIALMESH 2.0 DIAGNOSTIC REPORT ===")
            appendLine("Device: ${hw.deviceManufacturer} ${hw.deviceModel} | Android ${hw.androidVersionRelease} (API ${hw.androidSdkInt})")
            appendLine("Node Short ID: $localShortId | Fingerprint: $localSelfFingerprint")
            appendLine("Bluetooth Technologies:")
            BluetoothTechnology.entries.forEach { tech ->
                val detail = hw.technologies[tech]
                appendLine("  - ${tech.displayName}: ${detail?.status?.frenchLabel ?: "Inconnu"} (${detail?.detail ?: ""})")
            }
            appendLine("Active Voice Links (RFCOMM): ${tm.activeVoiceLinkCount} | Signaling-Only (BLE GATT): ${tm.activeSignalingOnlyLinkCount}")
            if (tm.selectionHistory.isNotEmpty()) {
                appendLine("Recent Transport Decisions:")
                tm.selectionHistory.take(8).forEach { dec ->
                    appendLine("  - [${dec.peerName ?: dec.peerAddress}] mode=${dec.peerMode.frenchLabel} voice=${dec.selectedVoiceTransport?.shortLabel ?: "NONE"} sig=${dec.selectedSignalingTransport?.shortLabel ?: "NONE"} (${dec.reason})")
                }
            }
            appendLine()
            append(baseReport)
        }
        return raw.lineSequence()
            .joinToString("\n") { line -> LogSanitizer.sanitizeMessage(line) }
    }

    fun postBanner(message: String) {
        navSlice.value = navSlice.value.copy(bannerMessage = message)
        bannerClearJob?.cancel()
        bannerClearJob = viewModelScope.launch {
            delay(4_000L)
            if (navSlice.value.bannerMessage == message) {
                navSlice.value = navSlice.value.copy(bannerMessage = null)
            }
        }
    }

    private fun mergePeers(
        btState: BluetoothManagerState,
        tmState: BluetoothTransportManagerState,
        routing: RoutingTableSnapshot,
        trustedMap: Map<String, TrustedPeerRecord>,
    ): List<PeerListItemUi> {
        val result = linkedMapOf<String, PeerListItemUi>()
        val knownAddresses = HashSet<String>()

        // 1. Direct confirmed RFCOMM neighbors
        btState.connectedPeers.values.forEach { peer ->
            val hex = peer.nodeId.toHex()
            val trusted = trustedMap[hex.lowercase()]
            val route = routing.activeRoutes[peer.nodeId]
            val caps = tmState.peerCapabilities[peer.bluetoothAddress]
            knownAddresses += peer.bluetoothAddress.uppercase()
            result["node:$hex"] = PeerListItemUi(
                key = "node:$hex",
                displayName = peer.displayName.ifBlank { trusted?.displayName ?: "Nœud ${peer.nodeId.shortId()}" },
                nodeIdHex = hex,
                shortNodeId = peer.nodeId.shortId(),
                bluetoothAddress = peer.bluetoothAddress,
                connectivity = PeerConnectivityBadge.DIRECT_CONNECTED,
                deviceMode = caps?.deviceMode ?: BluetoothDeviceMode.CLASSIC_ONLY,
                isVoiceCapable = true,
                isRelayCapable = peer.relayAvailable,
                hopCount = 1,
                rttMs = peer.rttMs,
                packetLossPercent = peer.packetLossRatio * 100.0,
                routeScore = route?.score,
                routeSummary = "Direct RFCOMM (1 saut)",
                rssiDbm = caps?.rssiDbm,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerifiedE2ee = trusted?.verifiedByUser == true,
                transportSelectionReason = "RFCOMM connecté",
            )
        }

        // 2. Multi-hop Mesh destinations reachable through a relay
        routing.activeRoutes.forEach { (destId, candidate) ->
            val hex = destId.toHex()
            val key = "node:$hex"
            if (!result.containsKey(key) && candidate.hopCount > 1) {
                val trusted = trustedMap[hex.lowercase()]
                result[key] = PeerListItemUi(
                    key = key,
                    displayName = trusted?.displayName?.takeIf { it.isNotBlank() } ?: "Nœud ${destId.shortId()}",
                    nodeIdHex = hex,
                    shortNodeId = destId.shortId(),
                    bluetoothAddress = trusted?.bluetoothAddress,
                    connectivity = PeerConnectivityBadge.REACHABLE_VIA_RELAY,
                    deviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
                    isVoiceCapable = true,
                    isRelayCapable = false,
                    hopCount = candidate.hopCount,
                    rttMs = candidate.estimatedRttMs,
                    packetLossPercent = candidate.packetLossRatio * 100.0,
                    routeScore = candidate.score,
                    routeSummary = "Relais (${candidate.hopCount} sauts • via ${candidate.nextHop.shortId()})",
                    rssiDbm = null,
                    safetyFingerprint = trusted?.safetyFingerprint,
                    isVerifiedE2ee = trusted?.verifiedByUser == true,
                    transportSelectionReason = "Routage Mesh multi-sauts sur RFCOMM",
                )
            }
        }

        // 3. Discovered, Bonded, and BLE-discovered devices not yet connected via RFCOMM
        val allAddresses = linkedSetOf<String>()
        btState.discoveredDevices.keys.forEach { allAddresses += it }
        btState.bondedDevices.forEach { allAddresses += it.address }
        tmState.peerCapabilities.keys.forEach { allAddresses += it }

        allAddresses.forEach { addr ->
            if (knownAddresses.contains(addr.uppercase())) return@forEach
            val classicDev = btState.discoveredDevices[addr] ?: btState.bondedDevices.firstOrNull { it.address == addr }
            val caps = tmState.peerCapabilities[addr]
            val pending = btState.pendingConnectionStates[addr]
            val gattConnected = container.transportManager.bleGattTransport.connectedSessions.value.containsKey(addr)
            val trusted = trustedMap.values.firstOrNull { it.bluetoothAddress.equals(addr, ignoreCase = true) }

            val badge = when {
                pending == PeerLinkState.CONNECTING_SOCKET || pending == PeerLinkState.CONFIRMING_HELLO ->
                    PeerConnectivityBadge.CONNECTING
                gattConnected -> PeerConnectivityBadge.GATT_SIGNALING_ONLY
                btState.bondedDevices.any { it.address.equals(addr, ignoreCase = true) } ->
                    PeerConnectivityBadge.PAIRED_OFFLINE
                else -> PeerConnectivityBadge.DISCOVERED_NEARBY
            }

            val mode = caps?.deviceMode ?: BluetoothDeviceMode.CLASSIC_ONLY
            val voiceCapable = caps?.isVoiceCapable ?: true
            val name = classicDev?.name?.takeIf { it.isNotBlank() }
                ?: caps?.name?.takeIf { it.isNotBlank() }
                ?: trusted?.displayName?.takeIf { it.isNotBlank() }
                ?: addr

            result["bt:$addr"] = PeerListItemUi(
                key = "bt:$addr",
                displayName = name,
                nodeIdHex = trusted?.nodeIdHex,
                shortNodeId = trusted?.nodeIdHex?.take(8) ?: caps?.nodeIdPrefixHex,
                bluetoothAddress = addr,
                connectivity = badge,
                deviceMode = mode,
                isVoiceCapable = voiceCapable,
                isRelayCapable = caps?.supportsRelay == true,
                hopCount = null,
                rttMs = null,
                packetLossPercent = null,
                routeScore = null,
                routeSummary = if (voiceCapable) mode.frenchLabel else "BLE uniquement (voix indisponible)",
                rssiDbm = caps?.rssiDbm ?: classicDev?.rssiDbm,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerifiedE2ee = trusted?.verifiedByUser == true,
                transportSelectionReason = null,
            )
        }

        return result.values.sortedWith(
            compareBy<PeerListItemUi> {
                when (it.connectivity) {
                    PeerConnectivityBadge.DIRECT_CONNECTED -> 0
                    PeerConnectivityBadge.REACHABLE_VIA_RELAY -> 1
                    PeerConnectivityBadge.CONNECTING -> 2
                    PeerConnectivityBadge.GATT_SIGNALING_ONLY -> 3
                    PeerConnectivityBadge.DISCOVERED_NEARBY -> 4
                    PeerConnectivityBadge.PAIRED_OFFLINE -> 5
                }
            }.thenBy { it.displayName.lowercase() },
        )
    }

    private fun mapCallUiState(
        callSnap: CallUiState,
        trustedMap: Map<String, TrustedPeerRecord>,
    ): CallScreenUiState {
        val visualPhase = when (callSnap.phase) {
            CallPhase.IDLE -> CallVisualPhase.IDLE
            CallPhase.CONNECTING_RFCOMM -> CallVisualPhase.CONNECTING_RFCOMM
            CallPhase.NEGOTIATING_E2EE_HANDSHAKE -> CallVisualPhase.HANDSHAKE_E2EE
            CallPhase.DIALING_OUTGOING -> CallVisualPhase.DIALING_RINGING
            CallPhase.INCOMING_RINGING -> CallVisualPhase.INCOMING_RINGING
            CallPhase.ACTIVE_CALL -> CallVisualPhase.ACTIVE_ENCRYPTED
            CallPhase.RECONNECTING -> CallVisualPhase.RECONNECTING
            CallPhase.ENDING, CallPhase.ENDED -> CallVisualPhase.ENDED_OR_FAILED
        }
        val pathLabels = buildList {
            if (callSnap.activeRoutePath.isNotEmpty()) {
                add("VOUS")
                callSnap.activeRoutePath.forEachIndexed { idx, nodeId ->
                    val name = trustedMap[nodeId.toHex().lowercase()]?.displayName
                        ?: if (idx == callSnap.activeRoutePath.lastIndex) callSnap.peerDisplayName else null
                    add(name?.takeIf { it.isNotBlank() } ?: nodeId.shortId())
                }
            }
        }
        return CallScreenUiState(
            isCallActiveOrPending = callSnap.isCallInProgress,
            isIncomingRinging = callSnap.phase == CallPhase.INCOMING_RINGING,
            phase = visualPhase,
            peerDisplayName = callSnap.peerDisplayName.ifBlank { "Aucun correspondant" },
            peerNodeIdHex = callSnap.peerNodeId?.toHex().orEmpty(),
            peerShortId = callSnap.peerNodeId?.shortId() ?: "----",
            peerBluetoothAddress = callSnap.peerBluetoothAddress,
            securityLevel = callSnap.securityLevel,
            safetyFingerprint = callSnap.safetyNumber?.shortHexFingerprint,
            fullSafetyNumberNumeric = callSnap.safetyNumber?.numericCode,
            isPeerVerified = callSnap.isPeerVerifiedByUser,
            activeTransportLabel = callSnap.activeTransportLabel,
            codecName = callSnap.codecName,
            codecFecEnabled = callSnap.codecFecEnabled,
            durationSeconds = callSnap.callDurationSeconds,
            bitrateBps = callSnap.currentBitrateBps,
            sampleRateHz = callSnap.audioSampleRateHz,
            estimatedLatencyMs = callSnap.estimatedLatencyMs,
            packetLossPercent = callSnap.packetLossPercent,
            jitterMs = callSnap.jitterMs,
            relayHopCount = callSnap.relayCount,
            routePathLabels = pathLabels,
            isMicMuted = callSnap.isMicMuted,
            isSpeakerphoneOn = callSnap.isSpeakerphoneEnabled,
            activeAudioRoute = callSnap.activeAudioRoute,
            availableAudioRoutes = callSnap.availableAudioRoutes,
            txMicLevelNormalized = callSnap.txAudioLevel.rmsNormalized,
            rxSpeakerLevelNormalized = callSnap.rxAudioLevel.rmsNormalized,
            statusDetailMessage = callSnap.endReason?.frenchLabel ?: callSnap.statusDetail,
        )
    }

    private data class NetworkBundle(
        val btState: BluetoothManagerState,
        val tmState: BluetoothTransportManagerState,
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
            require(modelClass.isAssignableFrom(MainViewModel::class.java))
            return MainViewModel(container) as T
        }
    }
}
