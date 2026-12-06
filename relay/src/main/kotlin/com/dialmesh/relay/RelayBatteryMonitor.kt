package com.dialmesh.relay

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Snapshot of device battery health used by [RelayEngine] to protect the relay owner's battery
 * (auto-gates relay advertising when battery drops below critical threshold unless charging).
 */
data class BatteryStatusSnapshot(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
) {
    val isCriticallyLowForRelay: Boolean
        get() = !isCharging && batteryPercent <= CRITICAL_BATTERY_PERCENT

    companion object {
        const val CRITICAL_BATTERY_PERCENT: Int = 15
    }
}

/**
 * Abstraction for querying current battery level & charging state so [RelayEngine] is 100%
 * unit-testable in JVM tests while reading Android [BatteryManager] on real phones.
 */
fun interface RelayBatteryMonitor {
    fun readStatus(): BatteryStatusSnapshot
}

class AndroidRelayBatteryMonitor(
    context: Context,
) : RelayBatteryMonitor {
    private val appContext = context.applicationContext
    private val batteryManager: BatteryManager? =
        appContext.getSystemService(BatteryManager::class.java)

    override fun readStatus(): BatteryStatusSnapshot {
        val percentFromManager = batteryManager
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 }

        val stickyIntent: Intent? = try {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }

        val percentFromIntent = stickyIntent?.let { intent ->
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                ((level * 100) / scale).coerceIn(0, 100)
            } else {
                null
            }
        }

        val statusExtra = stickyIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = statusExtra == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusExtra == BatteryManager.BATTERY_STATUS_FULL ||
            (batteryManager?.isCharging == true)

        return BatteryStatusSnapshot(
            batteryPercent = percentFromManager ?: percentFromIntent ?: 100,
            isCharging = isCharging,
        )
    }
}
