package com.brimdrop.android.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.util.Locale

enum class OemFamily {
    GOOGLE_PIXEL,
    SAMSUNG,
    XIAOMI,
    ONEPLUS_REALME_OPPO,
    GENERIC,
}

enum class KillAggressiveness {
    LOW,
    MODERATE,
    HIGH,
    VERY_HIGH,
}

data class OemBatteryGuidance(
    val family: OemFamily,
    val oemDisplayName: String,
    val aggressiveness: KillAggressiveness,
    val summary: String,
    val steps: List<String>,
    val primaryActionLabel: String,
)

/**
 * Detects Android OEM power-management skins (Google Pixel, Samsung One UI, Xiaomi HyperOS/MIUI,
 * OnePlus/Realme/OPPO ColorOS/OxygenOS) and provides exact settings intents and step-by-step
 * survival guidance for overnight 8+ hour background sync.
 */
object OemBatteryAdvisor {

    fun detectFamily(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): OemFamily {
        val combined = "$manufacturer $brand".lowercase(Locale.US)
        return when {
            combined.contains("google") || combined.contains("pixel") -> OemFamily.GOOGLE_PIXEL
            combined.contains("samsung") -> OemFamily.SAMSUNG
            combined.contains("xiaomi") ||
                combined.contains("redmi") ||
                combined.contains("poco") ||
                combined.contains("blackshark") -> OemFamily.XIAOMI
            combined.contains("oneplus") ||
                combined.contains("realme") ||
                combined.contains("oppo") -> OemFamily.ONEPLUS_REALME_OPPO
            else -> OemFamily.GENERIC
        }
    }

    fun guidanceFor(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): OemBatteryGuidance {
        return when (detectFamily(manufacturer, brand)) {
            OemFamily.GOOGLE_PIXEL -> OemBatteryGuidance(
                family = OemFamily.GOOGLE_PIXEL,
                oemDisplayName = "Google Pixel (Stock Android)",
                aggressiveness = KillAggressiveness.LOW,
                summary = "Pixel respects standard Android Doze and foreground services once battery usage is set to Unrestricted.",
                steps = listOf(
                    "Tap 'Exempt from Battery Optimization' and select Allow.",
                    "Open App Info -> App battery usage -> Allow background usage -> Unrestricted.",
                    "Keep the persistent Brimdrop sync notification enabled so Android retains connectedDevice priority.",
                ),
                primaryActionLabel = "Open Battery Settings",
            )
            OemFamily.SAMSUNG -> OemBatteryGuidance(
                family = OemFamily.SAMSUNG,
                oemDisplayName = "Samsung One UI",
                aggressiveness = KillAggressiveness.HIGH,
                summary = "Samsung Device Care automatically moves companion apps to Sleeping or Deep Sleeping apps unless exempted.",
                steps = listOf(
                    "Open App Info -> Battery -> select 'Unrestricted'.",
                    "Open Settings -> Battery -> Background usage limits -> Never auto sleeping apps -> add Brimdrop.",
                    "In Settings -> Battery -> Background usage limits, verify 'Put unused apps to sleep' does not list Brimdrop.",
                    "Keep the persistent Brimdrop sync notification enabled.",
                ),
                primaryActionLabel = "Open Samsung Battery Care",
            )
            OemFamily.XIAOMI -> OemBatteryGuidance(
                family = OemFamily.XIAOMI,
                oemDisplayName = "Xiaomi / Redmi / POCO (HyperOS / MIUI)",
                aggressiveness = KillAggressiveness.VERY_HIGH,
                summary = "HyperOS/MIUI PowerKeeper aggressively terminates background processes overnight unless Autostart and No Restrictions are both enabled.",
                steps = listOf(
                    "Open Security / App Info -> enable 'Autostart' (Background autostart) for Brimdrop.",
                    "Open App Info -> Battery saver -> select 'No restrictions'.",
                    "Open Recent Apps, long-press the Brimdrop card, and tap the Lock icon so HyperOS does not sweep the process.",
                    "Grant standard Android Battery Optimization exemption below.",
                ),
                primaryActionLabel = "Open HyperOS Autostart",
            )
            OemFamily.ONEPLUS_REALME_OPPO -> OemBatteryGuidance(
                family = OemFamily.ONEPLUS_REALME_OPPO,
                oemDisplayName = "OnePlus / Realme / OPPO (OxygenOS / ColorOS)",
                aggressiveness = KillAggressiveness.VERY_HIGH,
                summary = "ColorOS/OxygenOS freezes background companion services after screen-off unless auto-launch and background activity are explicitly allowed.",
                steps = listOf(
                    "Open App Info -> Battery usage -> enable 'Allow background activity' and 'Allow auto-launch'.",
                    "Disable 'Freeze app when unused' or 'Optimize standby' for Brimdrop in Battery -> More settings.",
                    "Lock Brimdrop in the Recent Apps switcher to prevent overnight memory cleanup.",
                    "Grant standard Android Battery Optimization exemption below.",
                ),
                primaryActionLabel = "Open ColorOS Auto-Launch",
            )
            OemFamily.GENERIC -> OemBatteryGuidance(
                family = OemFamily.GENERIC,
                oemDisplayName = manufacturer.ifBlank { "Android Device" },
                aggressiveness = KillAggressiveness.MODERATE,
                summary = "Allow unrestricted background battery usage so Brimdrop's encrypted QUIC link stays alive through Doze.",
                steps = listOf(
                    "Tap 'Exempt from Battery Optimization' and choose Allow.",
                    "In App Info -> Battery, set background usage to Unrestricted / Not Optimized.",
                    "Ensure Android notifications remain enabled for the Brimdrop Foreground Service.",
                ),
                primaryActionLabel = "Open App Battery Settings",
            )
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ).orEmpty()
        return enabled.contains(context.packageName)
    }

    fun batteryOptimizationExemptionIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    fun notificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    /**
     * Ordered candidate intents for OEM-specific AutoStart / PowerManager screens,
     * always ending with standard App Details settings as a safe universal fallback.
     */
    fun oemSpecificSettingsIntents(context: Context, family: OemFamily): List<Intent> {
        val pkg = context.packageName
        val candidates = mutableListOf<Intent>()
        when (family) {
            OemFamily.XIAOMI -> {
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    ),
                ).putExtra("package_name", pkg).putExtra("package_label", "Brimdrop")
            }
            OemFamily.SAMSUNG -> {
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.battery.ui.BatteryActivity",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.samsung.android.sm",
                        "com.samsung.android.sm.battery.ui.BatteryActivity",
                    ),
                )
            }
            OemFamily.ONEPLUS_REALME_OPPO -> {
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.startupapp.StartupAppListActivity",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.oplus.battery",
                        "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
                    ),
                )
            }
            OemFamily.GOOGLE_PIXEL, OemFamily.GENERIC -> {
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
        }
        candidates += appDetailsIntent(context)
        return candidates
    }

    fun launchBestOemSettings(context: Context, family: OemFamily): Boolean {
        for (intent in oemSpecificSettingsIntents(context, family)) {
            val resolved = intent.resolveActivity(context.packageManager)
            if (resolved != null) {
                return try {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Exception) {
                    continue
                }
            }
        }
        return false
    }
}
