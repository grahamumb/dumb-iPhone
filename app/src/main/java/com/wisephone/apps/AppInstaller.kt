package com.wisephone.apps

import android.content.Context
import android.content.pm.PackageManager

/** One step of the install (or removal) pipeline shown in the Apps tab. */
data class InstallStep(val title: String, val instructions: String, val done: Boolean)

/**
 * The ManageEngine side of installing an approved app.
 *
 * Phase 2 of the spec says not to guess ManageEngine endpoints. Until the API has been confirmed
 * against the owner's server (see docs/manageengine-api.md), [ManualAppInstaller] is used: each
 * ManageEngine step becomes a clear instruction for the owner to do in the console, and the final
 * "is it installed?" step is detected automatically on the phone.
 *
 * When the API is confirmed, add a `ManageEngineAppInstaller` implementing this interface and
 * swap it in AppContainer.
 */
interface AppInstaller {
    fun installSteps(packageName: String, appName: String): List<InstallStep>
    fun removalSteps(packageName: String, appName: String): List<InstallStep>
    fun isInstalled(packageName: String): Boolean
}

class ManualAppInstaller(private val context: Context) : AppInstaller {

    override fun installSteps(packageName: String, appName: String): List<InstallStep> {
        val installed = isInstalled(packageName)
        return listOf(
            InstallStep(
                "Add to App Repository",
                "ManageEngine console → Device Mgmt → App Repository → Add App → Android → " +
                    "Managed Google Play (or Play Store). Search \"$appName\" and approve $packageName.",
                done = installed,
            ),
            InstallStep(
                "Allow it to run",
                "Open the restriction profile that holds this phone's app allowlist, add $packageName " +
                    "to the allowed apps, save, and redeploy the profile.",
                done = installed,
            ),
            InstallStep(
                "Distribute to this phone",
                "App Repository → $appName → Distribute → choose this device → Distribute (silent install).",
                done = installed,
            ),
            InstallStep(
                "Installed on this phone",
                if (installed) "Detected on the phone." else "Waiting for the app to appear. This updates automatically.",
                done = installed,
            ),
        )
    }

    override fun removalSteps(packageName: String, appName: String): List<InstallStep> {
        val gone = !isInstalled(packageName)
        return listOf(
            InstallStep(
                "Uninstall from this phone",
                "ManageEngine console → App Repository → $appName → Installed devices → select this " +
                    "device → Remove / Uninstall.",
                done = gone,
            ),
            InstallStep(
                "Remove from allowlist",
                "Remove $packageName from the restriction profile's allowed apps, save, and redeploy.",
                done = false,
            ),
            InstallStep(
                "Gone from this phone",
                if (gone) "No longer installed." else "Waiting for the uninstall. This updates automatically.",
                done = gone,
            ),
        )
    }

    override fun isInstalled(packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }
}
