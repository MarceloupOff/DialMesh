package com.dialmesh.call

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.dialmesh.bluetooth.BluetoothPermissionChecker
import com.dialmesh.relay.RelayEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Process-level runtime holder registered by `:app`'s `DialMeshApplication` so [DialMeshForegroundService]
 * can observe live [CallController] + [RelayEngine] state and execute notification action buttons
 * (`ACTION_HANG_UP`, `ACTION_STOP_RELAY`) directly.
 */
object DialMeshServiceRuntimeBridge {
    @Volatile
    var callController: CallController? = null

    @Volatile
    var relayEngine: RelayEngine? = null

    @Volatile
    var contentIntentClass: Class<*>? = null

    fun register(
        callController: CallController,
        relayEngine: RelayEngine,
        mainActivityClass: Class<*>? = null,
    ) {
        this.callController = callController
        this.relayEngine = relayEngine
        this.contentIntentClass = mainActivityClass
    }

    fun clear() {
        callController = null
        relayEngine = null
        contentIntentClass = null
    }
}

/**
 * Pure helper computing the exact Android 14–16 (API 34–36 / Galaxy S25) foreground service type mask.
 *
 * CRITICAL ANDROID 14+ RULE:
 * - When ONLY Relay / Bluetooth RFCOMM listening is active (NO active voice call):
 *   returns ONLY `ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` — NEVER includes
 *   `FOREGROUND_SERVICE_TYPE_MICROPHONE` when not in a call or when `RECORD_AUDIO` is ungranted!
 * - Upgrades to `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or FOREGROUND_SERVICE_TYPE_MICROPHONE`
 *   ONLY when an active/accepted voice call uses the microphone AND `RECORD_AUDIO` is granted!
 */
object ForegroundServiceTypeResolver {
    fun resolveForegroundType(
        callPhase: CallPhase,
        hasBluetoothConnectPermission: Boolean,
        hasRecordAudioPermission: Boolean,
    ): Int {
        if (!hasBluetoothConnectPermission) {
            return 0
        }
        val needsMicrophone = (callPhase == CallPhase.ACTIVE_CALL || callPhase == CallPhase.RECONNECTING)
        return if (needsMicrophone && hasRecordAudioPermission) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
    }
}

/**
 * Android Foreground Service maintaining active E2EE Bluetooth Classic voice calls and/or
 * explicit user-consented multi-hop Relay Mode without background process termination.
 */
class DialMeshForegroundService : LifecycleService() {

    inner class LocalBinder : Binder() {
        val service: DialMeshForegroundService
            get() = this@DialMeshForegroundService
    }

    private val binder = LocalBinder()
    private var stateObserverJob: Job? = null
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var currentForegroundTypeMask: Int = 0
    private var isForegroundStarted: Boolean = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        observeRuntimeStates()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_HANG_UP -> {
                DialMeshServiceRuntimeBridge.callController?.hangUp()
                refreshForegroundNotificationAndLifecycle()
            }

            ACTION_STOP_RELAY -> {
                val relay = DialMeshServiceRuntimeBridge.relayEngine
                if (relay != null) {
                    lifecycleScope.launch {
                        relay.stopRelayImmediately()
                        refreshForegroundNotificationAndLifecycle()
                    }
                } else {
                    refreshForegroundNotificationAndLifecycle()
                }
            }

            ACTION_STOP_SERVICE -> {
                stopForegroundAndSelfCleanly()
            }

            else -> {
                refreshForegroundNotificationAndLifecycle()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        releaseWakeLockQuietly()
        super.onDestroy()
    }

    private fun observeRuntimeStates() {
        val controller = DialMeshServiceRuntimeBridge.callController
        val relay = DialMeshServiceRuntimeBridge.relayEngine
        if (controller == null || relay == null) return

        stateObserverJob?.cancel()
        stateObserverJob = lifecycleScope.launch {
            combine(controller.uiState, relay.state) { callSnap, relaySnap ->
                callSnap to relaySnap
            }.collect { (callSnap, relaySnap) ->
                val keepAlive = callSnap.isCallInProgress || relaySnap.userConsentEnabled
                if (!keepAlive && isForegroundStarted) {
                    stopForegroundAndSelfCleanly()
                } else if (keepAlive) {
                    promoteOrUpdateForeground(callSnap, relaySnap.userConsentEnabled, relaySnap.activeRelayedSessions.size)
                }
            }
        }
    }

    private fun refreshForegroundNotificationAndLifecycle() {
        val controller = DialMeshServiceRuntimeBridge.callController
        val relay = DialMeshServiceRuntimeBridge.relayEngine
        val callSnap = controller?.uiState?.value ?: CallUiState()
        val relayEnabled = relay?.state?.value?.userConsentEnabled == true
        val relayedCount = relay?.state?.value?.activeRelayedSessions?.size ?: 0

        if (!callSnap.isCallInProgress && !relayEnabled) {
            // Even if started right as state cleared, fulfill startForeground contract briefly before stopping
            if (!isForegroundStarted) {
                val btGranted = hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                if (btGranted) {
                    val notif = buildSessionNotification(callSnap, relayEnabled = false, relayedSessions = 0)
                    runCatching {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                        )
                        isForegroundStarted = true
                    }
                }
            }
            stopForegroundAndSelfCleanly()
            return
        }

        promoteOrUpdateForeground(callSnap, relayEnabled, relayedCount)
    }

    private fun promoteOrUpdateForeground(
        callSnap: CallUiState,
        relayEnabled: Boolean,
        relayedSessionsCount: Int,
    ) {
        val hasBtConnect = hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        val hasRecordAudio = hasPermission(Manifest.permission.RECORD_AUDIO)
        val resolvedType = ForegroundServiceTypeResolver.resolveForegroundType(
            callPhase = callSnap.phase,
            hasBluetoothConnectPermission = hasBtConnect,
            hasRecordAudioPermission = hasRecordAudio,
        )
        if (resolvedType == 0) {
            stopForegroundAndSelfCleanly()
            return
        }

        val notification = buildSessionNotification(callSnap, relayEnabled, relayedSessionsCount)
        if (!isForegroundStarted || resolvedType != currentForegroundTypeMask) {
            val started = runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    resolvedType,
                )
            }.isSuccess
            if (started) {
                isForegroundStarted = true
                currentForegroundTypeMask = resolvedType
            } else {
                stopForegroundAndSelfCleanly()
                return
            }
        } else {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, notification)
        }

        if (callSnap.isCallInProgress || relayedSessionsCount > 0) {
            acquireWakeLockIfNeeded()
        } else {
            releaseWakeLockQuietly()
        }
    }

    private fun buildSessionNotification(
        callSnap: CallUiState,
        relayEnabled: Boolean,
        relayedSessions: Int,
    ): Notification {
        val title: String
        val body: String

        when {
            callSnap.phase == CallPhase.ACTIVE_CALL || callSnap.phase == CallPhase.RECONNECTING -> {
                val peerLabel = callSnap.peerDisplayName.ifBlank { callSnap.peerNodeId?.shortId() ?: "Pair" }
                val mins = callSnap.callDurationSeconds / 60L
                val secs = callSnap.callDurationSeconds % 60L
                val timeStr = "%02d:%02d".format(mins, secs)
                val hopTag = if (callSnap.relayCount > 0) "${callSnap.relayCount} relais" else "direct"
                title = "Appel chiffré actif • $peerLabel ($timeStr)"
                body = if (callSnap.phase == CallPhase.RECONNECTING) {
                    "Reconnexion Bluetooth RFCOMM en cours…"
                } else {
                    "E2EE ChaCha20-Poly1305 ($hopTag) • ${callSnap.currentBitrateBps / 1000} kbps"
                }
            }

            callSnap.phase == CallPhase.INCOMING_RINGING -> {
                val peerLabel = callSnap.peerDisplayName.ifBlank { "Correspondant" }
                title = "Appel entrant chiffré • $peerLabel"
                body = "Ouvrez DialMesh pour accepter ou refuser"
            }

            callSnap.isCallInProgress -> {
                val peerLabel = callSnap.peerDisplayName.ifBlank { "Correspondant" }
                title = "Négociation 56K E2EE • $peerLabel"
                body = callSnap.statusDetail
            }

            relayEnabled -> {
                title = "Relais Bluetooth actif"
                body = if (relayedSessions > 0) {
                    "$relayedSessions session(s) chiffrée(s) relayée(s) • Micro désactivé"
                } else {
                    "En écoute RFCOMM pour relayer les pairs (sans accès audio)"
                }
            }

            else -> {
                title = "DialMesh Bluetooth RFCOMM"
                body = "Session terminée"
            }
        }

        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(
                if (callSnap.isCallInProgress) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_SERVICE,
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)

        DialMeshServiceRuntimeBridge.contentIntentClass?.let { activityCls ->
            val openIntent = Intent(this, activityCls).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPi = PendingIntent.getActivity(
                this,
                REQ_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(contentPi)
        }

        if (callSnap.isCallInProgress) {
            val hangUpIntent = Intent(this, DialMeshForegroundService::class.java).apply {
                action = ACTION_HANG_UP
            }
            val hangUpPi = PendingIntent.getService(
                this,
                REQ_HANG_UP,
                hangUpIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Raccrocher",
                hangUpPi,
            )
        }

        if (relayEnabled) {
            val stopRelayIntent = Intent(this, DialMeshForegroundService::class.java).apply {
                action = ACTION_STOP_RELAY
            }
            val stopRelayPi = PendingIntent.getService(
                this,
                REQ_STOP_RELAY,
                stopRelayIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                android.R.drawable.ic_lock_power_off,
                "Arrêter relais",
                stopRelayPi,
            )
        }

        return builder.build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Sessions vocales & Relais Bluetooth DialMesh",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Affiche l'état des appels vocaux chiffrés et du mode relais Bluetooth Classic"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLockIfNeeded() {
        if (partialWakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DialMesh::SessionWakeLock").apply {
            setReferenceCounted(false)
        }
        runCatching { wl.acquire(MAX_WAKELOCK_DURATION_MS) }
        partialWakeLock = wl
    }

    private fun releaseWakeLockQuietly() {
        val wl = partialWakeLock
        partialWakeLock = null
        if (wl != null && wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    private fun stopForegroundAndSelfCleanly() {
        releaseWakeLockQuietly()
        isForegroundStarted = false
        currentForegroundTypeMask = 0
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "dialmesh_session"
        const val NOTIFICATION_ID = 56_001

        const val ACTION_SYNC_SESSION = "com.dialmesh.call.action.SYNC_SESSION"
        const val ACTION_HANG_UP = "com.dialmesh.call.action.HANG_UP"
        const val ACTION_STOP_RELAY = "com.dialmesh.call.action.STOP_RELAY"
        const val ACTION_STOP_SERVICE = "com.dialmesh.call.action.STOP_SERVICE"

        private const val REQ_OPEN_APP = 100
        private const val REQ_HANG_UP = 101
        private const val REQ_STOP_RELAY = 102
        private const val MAX_WAKELOCK_DURATION_MS = 2 * 60 * 60 * 1000L // 2 hours safety cap

        /**
         * Starts or updates [DialMeshForegroundService] whenever an active call or Relay Mode is active,
         * provided `BLUETOOTH_CONNECT` runtime permission is granted on Android 12+.
         */
        fun startOrSync(context: Context) {
            val appCtx = context.applicationContext
            val btConnectGranted = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
            if (!btConnectGranted) return

            val intent = Intent(appCtx, DialMeshForegroundService::class.java).apply {
                action = ACTION_SYNC_SESSION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(appCtx, intent)
            } else {
                appCtx.startService(intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            appCtx.stopService(Intent(appCtx, DialMeshForegroundService::class.java))
        }
    }
}
