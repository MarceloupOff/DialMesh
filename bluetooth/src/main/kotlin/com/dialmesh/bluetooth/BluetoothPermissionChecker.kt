package com.dialmesh.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Describes an Android 12+ (API 31+) Bluetooth runtime permission required by DialMesh,
 * including a clear user-facing rationale.
 *
 * Note: DialMesh sets `minSdk = 31` and declares `BLUETOOTH_SCAN` with `neverForLocation`,
 * so location permissions (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`) are NEVER requested.
 */
enum class BluetoothPermissionRequirement(
    val manifestPermission: String,
    val title: String,
    val rationale: String,
    val requiredForRelay: Boolean,
) {
    SCAN(
        manifestPermission = Manifest.permission.BLUETOOTH_SCAN,
        title = "Bluetooth Scan",
        rationale = "Needed to discover nearby DialMesh phones over Bluetooth Classic without using GPS or location.",
        requiredForRelay = false,
    ),
    CONNECT(
        manifestPermission = Manifest.permission.BLUETOOTH_CONNECT,
        title = "Bluetooth Connect",
        rationale = "Needed to establish encrypted Bluetooth Classic RFCOMM voice and signaling links with paired or discovered peers.",
        requiredForRelay = false,
    ),
    ADVERTISE(
        manifestPermission = Manifest.permission.BLUETOOTH_ADVERTISE,
        title = "Bluetooth Discoverability",
        rationale = "Needed so nearby DialMesh callers and multi-hop relays can find this phone when you choose to make it discoverable.",
        requiredForRelay = true,
    ),
}

/**
 * Snapshot of current Bluetooth runtime permission grants.
 */
data class BluetoothPermissionStatus(
    val canScan: Boolean,
    val canConnect: Boolean,
    val canAdvertise: Boolean,
) {
    /** True when the phone can connect to paired peers over RFCOMM. */
    val canUsePairedPeers: Boolean get() = canConnect

    /** True when the phone can scan and connect for direct calls. */
    val canDiscoverAndCall: Boolean get() = canScan && canConnect

    /** True when all Bluetooth permissions (scan, connect, advertise) are granted. */
    val allGranted: Boolean get() = canScan && canConnect && canAdvertise

    /** Returns the list of missing permission requirements. */
    fun missingRequirements(includeAdvertise: Boolean = true): List<BluetoothPermissionRequirement> = buildList {
        if (!canScan) add(BluetoothPermissionRequirement.SCAN)
        if (!canConnect) add(BluetoothPermissionRequirement.CONNECT)
        if (includeAdvertise && !canAdvertise) add(BluetoothPermissionRequirement.ADVERTISE)
    }

    /** Exact Android manifest permission strings to pass to `RequestMultiplePermissions`. */
    fun missingManifestPermissions(includeAdvertise: Boolean = true): Array<String> =
        missingRequirements(includeAdvertise)
            .map { it.manifestPermission }
            .toTypedArray()
}

/**
 * Abstraction for checking Android 12+ (`minSdk = 31`) Bluetooth permissions.
 *
 * Never requests location permissions (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`)
 * because `BLUETOOTH_SCAN` is strictly scoped with `neverForLocation`.
 */
fun interface PermissionGrantChecker {
    fun isGranted(permission: String): Boolean
}

class BluetoothPermissionChecker(
    private val grantChecker: PermissionGrantChecker,
) {
    constructor(context: Context) : this(
        PermissionGrantChecker { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
    )

    fun checkStatus(): BluetoothPermissionStatus {
        return BluetoothPermissionStatus(
            canScan = grantChecker.isGranted(Manifest.permission.BLUETOOTH_SCAN),
            canConnect = grantChecker.isGranted(Manifest.permission.BLUETOOTH_CONNECT),
            canAdvertise = grantChecker.isGranted(Manifest.permission.BLUETOOTH_ADVERTISE),
        )
    }

    fun hasConnectPermission(): Boolean =
        grantChecker.isGranted(Manifest.permission.BLUETOOTH_CONNECT)

    fun hasScanPermission(): Boolean =
        grantChecker.isGranted(Manifest.permission.BLUETOOTH_SCAN)

    fun hasAdvertisePermission(): Boolean =
        grantChecker.isGranted(Manifest.permission.BLUETOOTH_ADVERTISE)

    fun rationaleFor(requirement: BluetoothPermissionRequirement): String =
        requirement.rationale

    companion object {
        /**
         * Canonical list of permissions DialMesh may ever request for Bluetooth.
         * Explicitly excludes any location permission.
         */
        val REQUIRED_PERMISSIONS: List<String> = listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
    }
}
