package com.dialmesh.app.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dialmesh.app.BuildConfig
import com.dialmesh.app.R
import com.dialmesh.app.di.DialMeshContainer
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.model.RenamePeerDialogState
import com.dialmesh.app.model.RuntimePermissionsUiState
import com.dialmesh.app.model.SafetyVerificationDialogState
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothDeviceMode
import com.dialmesh.bluetooth.BluetoothManagerState
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.BluetoothTransportManagerState
import com.dialmesh.bluetooth.PeerLinkState
import com.dialmesh.call.CallPhase
import com.dialmesh.call.CallUiState
import com.dialmesh.messaging.MessagingSnapshot
import com.dialmesh.protocol.NodeId
import com.dialmesh.security.PeerTrustVerifier
import com.dialmesh.security.SafetyNumber
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.ConnectionHistoryEntry
import com.dialmesh.storage.PeerLocalProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(
    private val container: DialMeshContainer,
) : ViewModel() {

    private data class LocalNavSlice(
        val currentScreen: DialMeshScreen = DialMeshScreen.MESSAGES,
        val previousScreen: DialMeshScreen = DialMeshScreen.MESSAGES,
        val activePeerFilter: PeerFilterTab = PeerFilterTab.ALL,
        val selectedDialKey: String? = null,
        val permissions: RuntimePermissionsUiState = RuntimePermissionsUiState(),
        val safetyDialog: SafetyVerificationDialogState? = null,
        val renamePeerDialog: RenamePeerDialogState? = null,
        val activeConversationIdHex: String? = null,
        val showNewConversationPicker: Boolean = false,
        val showConversationInfo: Boolean = false,
        val pendingDialPeerName: String? = null,
        val bannerMessage: String? = null,
    )

    private val navSlice = MutableStateFlow(LocalNavSlice())
    private var bannerClearJob: Job? = null
    private var lastObservedTrafficBytes: Long = 0L

    private fun str(@StringRes resId: Int, fallback: String, vararg args: Any): String =
        container.getString(resId, *args) ?: fallback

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
        container.trustedPeerStore.peers,
    ) { btState, tmState, trustedMap ->
        NetworkBundle(btState, tmState, trustedMap)
    }

    private val profileBundleFlow = combine(
        container.peerProfileStore.profiles,
        container.peerProfileStore.connectionHistory,
    ) { profiles, history ->
        ProfileBundle(profiles, history)
    }

    private val systemBundleFlow = combine(
        container.callController.uiState,
        container.settingsRepository.settings,
    ) { callSnap, settings ->
        SystemBundle(callSnap, settings)
    }

    val uiState: StateFlow<AppUiState> = combine(
        navSlice,
        networkBundleFlow,
        profileBundleFlow,
        systemBundleFlow,
        container.messagingEngine.snapshot,
    ) { local, net, prof, sys, msgSnap ->
        val peerItems = mergePeers(
            btState = net.btState,
            tmState = net.tmState,
            trustedMap = net.trustedPeers,
            profiles = prof.profiles,
        )
        val baseCall = mapCallUiState(sys.callState, net.trustedPeers, prof.profiles)
        val mappedCall = if (baseCall.phase == CallVisualPhase.IDLE && local.pendingDialPeerName != null) {
            baseCall.copy(
                phase = CallVisualPhase.DIALING_RINGING,
                peerDisplayName = local.pendingDialPeerName,
            )
        } else {
            baseCall
        }

        val currentTraffic = net.btState.connectedPeers.values.sumOf { it.bytesSent + it.bytesReceived }
        val trafficDelta = currentTraffic > lastObservedTrafficBytes
        lastObservedTrafficBytes = currentTraffic

        AppUiState(
            currentScreen = local.currentScreen,
            previousScreen = local.previousScreen,
            activePeerFilter = local.activePeerFilter,
            localDisplayName = container.localBluetoothDisplayName,
            localNodeIdHex = localNodeIdHex,
            localShortNodeId = localShortId,
            localIdentityFingerprint = localSelfFingerprint,
            adapterState = net.btState.adapterState,
            isBluetoothSupported = container.transport.isSupported,
            isRfcommServerListening = net.btState.isListeningServer,
            isDiscoveringBluetooth = net.btState.isDiscovering,
            isBleScanning = container.transportManager.bleAdvertisingTransport.isScanning.value,
            isTrafficActive = trafficDelta || (mappedCall.phase == CallVisualPhase.ACTIVE_ENCRYPTED && currentTraffic > 0L),
            totalMeasuredTrafficBytes = currentTraffic,
            permissions = local.permissions,
            transportManagerState = net.tmState,
            peers = peerItems,
            connectionHistory = prof.history,
            selectedDialTargetKey = local.selectedDialKey ?: peerItems.firstOrNull()?.key,
            callUi = mappedCall,
            messagingSnapshot = msgSnap,
            activeConversationIdHex = local.activeConversationIdHex,
            showNewConversationPicker = local.showNewConversationPicker,
            showConversationInfo = local.showConversationInfo,
            settings = sys.settings,
            trustedPeers = net.trustedPeers.values.sortedByDescending { it.lastSeenEpochMs },
            safetyDialog = local.safetyDialog,
            renamePeerDialog = local.renamePeerDialog,
            transientBannerMessage = local.bannerMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppUiState(
            localDisplayName = container.localBluetoothDisplayName,
            localNodeIdHex = localNodeIdHex,
            localShortNodeId = localShortId,
            localIdentityFingerprint = localSelfFingerprint,
            isBluetoothSupported = container.transport.isSupported,
            transportManagerState = container.transportManager.state.value,
            settings = container.settingsRepository.settings.value,
        ),
    )

    fun navigateTo(screen: DialMeshScreen) {
        val current = navSlice.value.currentScreen
        if (current == screen) return
        when (screen) {
            DialMeshScreen.BLUETOOTH -> {
                container.transportManager.refreshHardwareAndSnapshot()
            }
            else -> Unit
        }
        navSlice.value = navSlice.value.copy(
            previousScreen = if (current.isPrimaryTab) current else navSlice.value.previousScreen,
            currentScreen = screen,
        )
    }

    /**
     * Coherent back-button navigation: sub-screens return to previous primary tab,
     * non-HOME tabs return to HOME. Returns `true` if back navigation was handled.
     */
    fun navigateBack(): Boolean {
        val slice = navSlice.value
        if (slice.renamePeerDialog != null) {
            dismissRenamePeerDialog()
            return true
        }
        if (slice.safetyDialog != null) {
            dismissSafetyDialog()
            return true
        }
        if (slice.showConversationInfo) {
            dismissConversationInfo()
            return true
        }
        if (slice.showNewConversationPicker) {
            dismissNewConversationPicker()
            return true
        }
        if (slice.currentScreen == DialMeshScreen.MESSAGES && slice.activeConversationIdHex != null) {
            closeActiveConversation()
            return true
        }
        if (!slice.currentScreen.isPrimaryTab) {
            navSlice.value = slice.copy(currentScreen = slice.previousScreen)
            return true
        }
        if (slice.currentScreen != DialMeshScreen.MESSAGES) {
            navSlice.value = slice.copy(currentScreen = DialMeshScreen.MESSAGES)
            return true
        }
        return false
    }

    fun selectPeerFilter(filter: PeerFilterTab) {
        navSlice.value = navSlice.value.copy(activePeerFilter = filter)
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
        postBanner(str(R.string.banner_hw_refreshed, "Bluetooth hardware capabilities refreshed."))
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
            postBanner(str(R.string.banner_scan_failed, "Unable to start Bluetooth scan."))
        } else {
            postBanner(str(R.string.banner_scan_started, "Bluetooth Classic + BLE scan started…"))
        }
    }

    fun stopBluetoothDiscovery() {
        container.transportManager.stopAllDiscovery()
    }

    fun refreshBondedDevices() {
        container.connectionManager.refreshBondedDevices()
        container.transportManager.refreshHardwareAndSnapshot()
        postBanner(str(R.string.banner_bonded_refreshed, "Paired devices refreshed."))
    }

    fun connectRfcommToPeer(peer: PeerListItemUi) {
        val address = peer.bluetoothAddress ?: run {
            postBanner(str(R.string.banner_bt_addr_unknown, "Unknown Bluetooth address."))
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

        val autoReconnect = container.settingsRepository.settings.value.autoReconnectEnabled
        viewModelScope.launch {
            postBanner(str(R.string.banner_connecting_rfcomm, "Connecting RFCOMM to ${peer.displayName}…", peer.displayName))
            val result = container.connectionManager.connectToAddress(
                address = address,
                enableAutoReconnect = autoReconnect,
            )
            result.fold(
                onSuccess = { info ->
                    postBanner(str(R.string.banner_connected_rfcomm, "Connected via RFCOMM to ${info.displayName}.", info.displayName, info.nodeId.shortId()))
                },
                onFailure = { err ->
                    val errDetail = err.message ?: str(R.string.banner_out_of_range, "out of range")
                    postBanner(str(R.string.banner_rfcomm_failed, "RFCOMM link failed: $errDetail", errDetail))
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
        postBanner(str(R.string.banner_conn_closed, "Connection closed with ${peer.displayName}.", peer.displayName))
    }

    fun togglePeerFavorite(peer: PeerListItemUi) {
        viewModelScope.launch {
            val next = !peer.isFavorite
            container.peerProfileStore.setFavorite(peer.profileKey, next)
            postBanner(
                if (next) str(R.string.banner_fav_added, "${peer.displayName} added to favorites.", peer.displayName)
                else str(R.string.banner_fav_removed, "${peer.displayName} removed from favorites.", peer.displayName),
            )
        }
    }

    fun openRenamePeerDialog(peer: PeerListItemUi) {
        navSlice.value = navSlice.value.copy(
            renamePeerDialog = RenamePeerDialogState(
                profileKey = peer.profileKey,
                originalName = peer.originalName,
                currentAlias = peer.customAlias ?: peer.displayName,
            ),
        )
    }

    fun dismissRenamePeerDialog() {
        navSlice.value = navSlice.value.copy(renamePeerDialog = null)
    }

    fun savePeerAlias(profileKey: String, alias: String) {
        viewModelScope.launch {
            container.peerProfileStore.setCustomAlias(profileKey, alias)
            dismissRenamePeerDialog()
            postBanner(str(R.string.banner_alias_updated, "Local device name updated."))
        }
    }

    fun clearConnectionHistory() {
        viewModelScope.launch {
            container.peerProfileStore.clearHistory()
            postBanner(str(R.string.banner_history_cleared, "Connection history cleared."))
        }
    }

    fun startCallToPeer(peer: PeerListItemUi) {
        if (!peer.isVoiceCapable) {
            postBanner(str(R.string.banner_call_ble_only, "Voice call unavailable: ${peer.displayName} is BLE only.", peer.displayName))
            return
        }
        navigateTo(DialMeshScreen.CALL)
        navSlice.value = navSlice.value.copy(pendingDialPeerName = peer.displayName)

        val knownHex = peer.nodeIdHex
        if (knownHex != null) {
            val targetId = runCatching { NodeId.fromHex(knownHex) }.getOrNull()
            if (targetId != null) {
                val started = container.callController.startOutgoingCall(
                    targetNodeId = targetId,
                    bluetoothAddress = peer.bluetoothAddress,
                    peerDisplayNameHint = peer.displayName,
                )
                navSlice.value = navSlice.value.copy(pendingDialPeerName = null)
                if (!started) {
                    postBanner(str(R.string.banner_call_start_failed, "Unable to start call."))
                }
                return
            }
        }

        val btAddress = peer.bluetoothAddress
        if (btAddress.isNullOrBlank()) {
            navSlice.value = navSlice.value.copy(pendingDialPeerName = null)
            postBanner(str(R.string.banner_peer_id_not_found, "Contact ID not found."))
            return
        }

        val autoReconnect = container.settingsRepository.settings.value.autoReconnectEnabled
        viewModelScope.launch {
            val connected = container.connectionManager.connectToAddress(
                address = btAddress,
                enableAutoReconnect = autoReconnect,
            )
            if (navSlice.value.pendingDialPeerName == null) return@launch
            connected.fold(
                onSuccess = { peerInfo ->
                    val started = container.callController.startOutgoingCall(
                        targetNodeId = peerInfo.nodeId,
                        bluetoothAddress = peerInfo.bluetoothAddress,
                        peerDisplayNameHint = peer.displayName,
                    )
                    navSlice.value = navSlice.value.copy(pendingDialPeerName = null)
                    if (!started) {
                        postBanner(str(R.string.banner_call_launch_failed, "Unable to call ${peerInfo.displayName}.", peerInfo.displayName))
                    }
                },
                onFailure = {
                    navSlice.value = navSlice.value.copy(pendingDialPeerName = null)
                    postBanner(str(R.string.banner_peer_unreachable, "Unable to reach ${peer.displayName}.", peer.displayName))
                },
            )
        }
    }

    fun acceptIncomingCall() {
        val ok = container.callController.acceptIncomingCall()
        if (ok) {
            navigateTo(DialMeshScreen.CALL)
        } else {
            postBanner(str(R.string.banner_call_accept_failed, "Unable to accept call."))
        }
    }

    fun rejectIncomingCall() {
        container.callController.rejectIncomingCall("Refusé par l'utilisateur")
    }

    fun hangUpCall() {
        navSlice.value = navSlice.value.copy(pendingDialPeerName = null)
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
        postBanner(str(R.string.banner_audio_output, "Audio output: ${route.frenchLabel}", route.frenchLabel))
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
            postBanner(str(R.string.banner_peer_removed, "Contact removed from local list."))
        }
    }

    fun updateDisplayName(name: String) {
        viewModelScope.launch {
            container.settingsRepository.updateDisplayName(name)
            postBanner(str(R.string.banner_node_name_updated, "Node name updated."))
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            container.settingsRepository.updateThemeMode(mode)
        }
    }

    fun updateReduceAnimationsOverride(reduce: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateReduceAnimationsOverride(reduce)
        }
    }

    fun updateAnimationIntensity(intensity: AnimationIntensity) {
        viewModelScope.launch {
            container.settingsRepository.updateAnimationIntensity(intensity)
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

    fun updateAutoReconnectEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateAutoReconnectEnabled(enabled)
        }
    }

    fun updateAudioQuality(profile: AudioQualityProfile) {
        viewModelScope.launch {
            container.settingsRepository.updateAudioQuality(profile)
            postBanner(str(R.string.banner_opus_quality, "Opus quality: ${profile.targetBitrateBps / 1000} kbps.", profile.targetBitrateBps / 1000))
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

    fun updateMessagingReadReceiptsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateMessagingReadReceiptsEnabled(enabled)
        }
    }

    fun updateMaxQueuedMessages(maxQueued: Int) {
        viewModelScope.launch {
            container.settingsRepository.updateMaxQueuedMessages(maxQueued)
        }
    }

    // ---- DialMesh 3.1 Messaging Actions ----

    fun openNewConversationPicker() {
        navSlice.value = navSlice.value.copy(showNewConversationPicker = true)
    }

    fun dismissNewConversationPicker() {
        navSlice.value = navSlice.value.copy(showNewConversationPicker = false)
    }

    fun openConversationInfo() {
        navSlice.value = navSlice.value.copy(showConversationInfo = true)
    }

    fun dismissConversationInfo() {
        navSlice.value = navSlice.value.copy(showConversationInfo = false)
    }

    fun openConversationWithPeer(peer: PeerListItemUi) {
        val nodeHex = peer.nodeIdHex
        if (nodeHex.isNullOrBlank()) {
            val addr = peer.bluetoothAddress
            if (addr.isNullOrBlank()) {
                postBanner(str(R.string.banner_msg_connect_first, "Connect this device via RFCOMM first."))
                return
            }
            val autoReconnect = container.settingsRepository.settings.value.autoReconnectEnabled
            viewModelScope.launch {
                postBanner(str(R.string.banner_msg_connecting, "Connecting RFCOMM with ${peer.displayName}…", peer.displayName))
                container.connectionManager.connectToAddress(addr, enableAutoReconnect = autoReconnect).fold(
                    onSuccess = { info ->
                        val conv = container.messagingEngine.openConversation(
                            peerNodeIdHex = info.nodeId.toHex(),
                            peerDisplayName = peer.displayName,
                            peerBluetoothAddress = info.bluetoothAddress,
                        )
                        navSlice.value = navSlice.value.copy(
                            currentScreen = DialMeshScreen.MESSAGES,
                            activeConversationIdHex = conv.conversationIdHex,
                            showNewConversationPicker = false,
                        )
                    },
                    onFailure = { err ->
                        val errDetail = err.message ?: str(R.string.banner_out_of_range, "out of range")
                        postBanner(str(R.string.banner_msg_conn_failed, "RFCOMM connection failed: $errDetail", errDetail))
                    },
                )
            }
            return
        }
        viewModelScope.launch {
            val conv = container.messagingEngine.openConversation(
                peerNodeIdHex = nodeHex,
                peerDisplayName = peer.displayName,
                peerBluetoothAddress = peer.bluetoothAddress,
            )
            navSlice.value = navSlice.value.copy(
                currentScreen = DialMeshScreen.MESSAGES,
                activeConversationIdHex = conv.conversationIdHex,
                showNewConversationPicker = false,
            )
            container.messagingEngine.markConversationRead(conv.conversationIdHex)
        }
    }

    fun openConversationById(conversationIdHex: String) {
        container.messageNotificationManager?.cancelForConversation(conversationIdHex)
        navSlice.value = navSlice.value.copy(
            currentScreen = DialMeshScreen.MESSAGES,
            activeConversationIdHex = conversationIdHex,
            showNewConversationPicker = false,
            showConversationInfo = false,
        )
        viewModelScope.launch {
            container.messagingEngine.markConversationRead(conversationIdHex)
        }
    }

    fun closeActiveConversation() {
        navSlice.value = navSlice.value.copy(
            activeConversationIdHex = null,
            showConversationInfo = false,
        )
    }

    fun sendTextMessage(conversationIdHex: String, text: String) {
        viewModelScope.launch {
            val res = container.messagingEngine.sendTextMessage(conversationIdHex, text)
            res.onFailure { err ->
                postBanner(err.message ?: str(R.string.banner_msg_send_failed, "Unable to send message."))
            }
        }
    }

    fun sendMediaChunks(conversationIdHex: String, chunks: List<String>) {
        if (chunks.isEmpty()) return
        viewModelScope.launch {
            for (chunk in chunks) {
                val res = container.messagingEngine.sendTextMessage(conversationIdHex, chunk)
                if (res.isFailure) {
                    postBanner(res.exceptionOrNull()?.message ?: str(R.string.banner_msg_send_failed, "Unable to send message."))
                    break
                }
            }
        }
    }

    fun retryTextMessage(messageIdHex: String) {
        viewModelScope.launch {
            val ok = container.messagingEngine.retryMessage(messageIdHex)
            postBanner(
                if (ok) str(R.string.banner_msg_retry_started, "RFCOMM resend attempt started.")
                else str(R.string.banner_msg_waiting_reconnect, "Waiting for RFCOMM reconnection."),
            )
        }
    }

    fun deleteTextMessage(messageIdHex: String) {
        viewModelScope.launch {
            container.messagingEngine.deleteMessage(messageIdHex)
            postBanner(str(R.string.banner_msg_deleted, "Message deleted locally."))
        }
    }

    fun deleteConversation(conversationIdHex: String) {
        viewModelScope.launch {
            container.messagingEngine.deleteConversation(conversationIdHex)
            if (navSlice.value.activeConversationIdHex == conversationIdHex) {
                navSlice.value = navSlice.value.copy(
                    activeConversationIdHex = null,
                    showConversationInfo = false,
                )
            }
            postBanner(str(R.string.banner_conv_deleted, "Conversation deleted locally."))
        }
    }

    fun toggleConversationFavorite(conversationIdHex: String, favorite: Boolean) {
        viewModelScope.launch {
            container.messagingEngine.toggleConversationFavorite(conversationIdHex, favorite)
        }
    }

    fun resetSettingsToDefaults() {
        viewModelScope.launch {
            container.settingsRepository.resetToDefaults()
            postBanner(str(R.string.banner_settings_reset, "Settings reset to defaults."))
        }
    }

    fun clearDiagnosticLogs() {
        container.logger.clear()
        postBanner(str(R.string.banner_logs_cleared, "Technical log cleared."))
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
        trustedMap: Map<String, TrustedPeerRecord>,
        profiles: Map<String, PeerLocalProfile>,
    ): List<PeerListItemUi> {
        val result = linkedMapOf<String, PeerListItemUi>()
        val knownAddresses = HashSet<String>()
        val radioOff = btState.adapterState != AdapterRadioState.ON

        fun findProfile(vararg keys: String?): PeerLocalProfile? =
            keys.firstNotNullOfOrNull { k -> k?.trim()?.lowercase()?.let { profiles[it] } }

        // 1. Direct confirmed RFCOMM neighbors
        btState.connectedPeers.values.forEach { peer ->
            val hex = peer.nodeId.toHex()
            val trusted = trustedMap[hex.lowercase()]
            val caps = tmState.peerCapabilities[peer.bluetoothAddress]
            val profileKey = peer.bluetoothAddress.lowercase()
            val prof = findProfile(peer.bluetoothAddress, hex)
            val originalName = peer.displayName.ifBlank { trusted?.displayName ?: "Nœud ${peer.nodeId.shortId()}" }
            knownAddresses += peer.bluetoothAddress.uppercase()
            result["node:$hex"] = PeerListItemUi(
                key = "node:$hex",
                profileKey = profileKey,
                displayName = prof?.customAlias ?: originalName,
                originalName = originalName,
                customAlias = prof?.customAlias,
                isFavorite = prof?.isFavorite == true,
                lastConnectedEpochMs = prof?.lastConnectedEpochMs ?: peer.connectedAtMs,
                lastTransportLabel = prof?.lastTransportLabel ?: "RFCOMM",
                nodeIdHex = hex,
                shortNodeId = peer.nodeId.shortId(),
                bluetoothAddress = peer.bluetoothAddress,
                connectivity = PeerConnectivityBadge.DIRECT_CONNECTED,
                deviceMode = caps?.deviceMode ?: BluetoothDeviceMode.CLASSIC_ONLY,
                isVoiceCapable = true,
                isRelayCapable = false,
                hopCount = 1,
                rttMs = peer.rttMs,
                packetLossPercent = peer.packetLossRatio * 100.0,
                routeScore = null,
                routeSummary = "Direct RFCOMM",
                rssiDbm = caps?.rssiDbm,
                bytesTransferred = peer.bytesSent + peer.bytesReceived,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerifiedE2ee = trusted?.verifiedByUser == true,
                transportSelectionReason = "RFCOMM connecté",
            )
        }

        // 2. Discovered, Bonded, and BLE-discovered devices not yet connected via RFCOMM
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
            val prof = findProfile(addr, trusted?.nodeIdHex)

            val badge = when {
                radioOff -> PeerConnectivityBadge.UNAVAILABLE
                pending == PeerLinkState.CONNECTING_SOCKET || pending == PeerLinkState.CONFIRMING_HELLO || pending == PeerLinkState.RECONNECTING ->
                    PeerConnectivityBadge.CONNECTING
                pending == PeerLinkState.FAILED -> PeerConnectivityBadge.DISCONNECTED
                gattConnected -> PeerConnectivityBadge.GATT_SIGNALING_ONLY
                btState.bondedDevices.any { it.address.equals(addr, ignoreCase = true) } ->
                    PeerConnectivityBadge.PAIRED_OFFLINE
                else -> PeerConnectivityBadge.DISCOVERED_NEARBY
            }

            val mode = caps?.deviceMode ?: BluetoothDeviceMode.CLASSIC_ONLY
            val voiceCapable = caps?.isVoiceCapable ?: true
            val originalName = classicDev?.name?.takeIf { it.isNotBlank() }
                ?: caps?.name?.takeIf { it.isNotBlank() }
                ?: trusted?.displayName?.takeIf { it.isNotBlank() }
                ?: addr

            result["bt:$addr"] = PeerListItemUi(
                key = "bt:$addr",
                profileKey = addr.lowercase(),
                displayName = prof?.customAlias ?: originalName,
                originalName = originalName,
                customAlias = prof?.customAlias,
                isFavorite = prof?.isFavorite == true,
                lastConnectedEpochMs = prof?.lastConnectedEpochMs,
                lastTransportLabel = prof?.lastTransportLabel,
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
                    PeerConnectivityBadge.DISCONNECTED -> 6
                    PeerConnectivityBadge.UNAVAILABLE -> 7
                }
            }.thenByDescending { it.isFavorite }.thenBy { it.displayName.lowercase() },
        )
    }

    private fun mapCallUiState(
        callSnap: CallUiState,
        trustedMap: Map<String, TrustedPeerRecord>,
        profiles: Map<String, PeerLocalProfile>,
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
        val aliasName = callSnap.peerBluetoothAddress?.lowercase()?.let { profiles[it]?.customAlias }
            ?: callSnap.peerNodeId?.toHex()?.lowercase()?.let { profiles[it]?.customAlias }
        val peerName = aliasName ?: callSnap.peerDisplayName.ifBlank { "Aucun correspondant" }
        val pathLabels = buildList {
            if (callSnap.activeRoutePath.isNotEmpty()) {
                add("VOUS")
                callSnap.activeRoutePath.forEachIndexed { idx, nodeId ->
                    val name = trustedMap[nodeId.toHex().lowercase()]?.displayName
                        ?: if (idx == callSnap.activeRoutePath.lastIndex) peerName else null
                    add(name?.takeIf { it.isNotBlank() } ?: nodeId.shortId())
                }
            }
        }
        return CallScreenUiState(
            isCallActiveOrPending = callSnap.isCallInProgress,
            isIncomingRinging = callSnap.phase == CallPhase.INCOMING_RINGING,
            phase = visualPhase,
            peerDisplayName = peerName,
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
        val trustedPeers: Map<String, TrustedPeerRecord>,
    )

    private data class ProfileBundle(
        val profiles: Map<String, PeerLocalProfile>,
        val history: List<ConnectionHistoryEntry>,
    )

    private data class SystemBundle(
        val callState: CallUiState,
        val settings: com.dialmesh.storage.DialMeshSettings,
    )

    class Factory(private val container: DialMeshContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java))
            return MainViewModel(container) as T
        }
    }
}
