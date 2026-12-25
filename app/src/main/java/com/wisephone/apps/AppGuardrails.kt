package com.wisephone.apps

/**
 * Hard-coded rules that no LLM answer can override. Checked before Claude evaluates a request and
 * again afterwards (with the category Claude reports), so a persuasive "reason" can't talk past it.
 *
 * To change these you have to change the source and ship a new APK through ManageEngine,
 * which is the point.
 */
object AppGuardrails {

    /** Exact package names that are never allowed. */
    private val DENIED_PACKAGES = setOf(
        // Browsers (Wisephone must stay the only browser)
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
        "com.microsoft.emmx", "com.duckduckgo.mobile.android", "com.vivaldi.browser",
        "com.kiwibrowser.browser", "com.UCMobile.intl", "com.uc.browser.en", "com.ecosia.android",
        "com.yandex.browser", "com.cloudmosa.puffinFree", "mark.via.gp", "com.mi.globalbrowser",
        "org.torproject.torbrowser", "com.google.android.googlequicksearchbox",
        // App stores / sideloading
        "com.android.vending", "com.sec.android.app.samsungapps", "com.amazon.venezia",
        "org.fdroid.fdroid", "com.aurora.store", "com.apkpure.aegon", "com.uptodown",
        "com.huawei.appmarket", "com.xiaomi.mipicks", "com.farsitel.bazaar",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
        // VPNs / proxies / Tor
        "com.nordvpn.android", "com.expressvpn.vpn", "net.mullvad.mullvadvpn", "ch.protonvpn.android",
        "com.protonvpn.android", "com.wireguard.android", "de.blinkt.openvpn", "net.openvpn.openvpn",
        "com.cloudflare.onedotonedotone", "org.torproject.android", "com.surfshark.vpnclient.android",
        "free.vpn.unblock.proxy.turbovpn", "com.privateinternetaccess.android", "hotspotshield.android.vpn",
        "com.tunnelbear.android", "com.windscribe.vpn", "org.outline.android.client", "com.psiphon3",
        // Tools that can change or remove device management / system state
        "com.manageengine.mdm.android", "moe.shizuku.privileged.api", "com.draco.ladb",
        "com.termux", "com.catchingnow.icebox", "com.oasisfeng.island", "com.oasisfeng.greenify",
        "com.machiav3lli.backup", "com.samsung.android.goodlock", "com.topjohnwu.magisk",
        "io.github.huskydg.magisk", "me.weishu.kernelsu", "com.samsung.android.knox.containeragent",
        "com.wisephone",
    )

    /** Package prefixes owned by browser, VPN or store vendors. */
    private val DENIED_PREFIXES = listOf(
        "org.mozilla.", "com.opera.", "com.brave.", "com.nordvpn.", "com.expressvpn.", "com.surfshark.",
        "com.protonvpn.", "ch.protonvpn.", "org.torproject.", "com.aurora.", "org.fdroid.",
        "com.hola.", "com.avast.android.secureline", "com.kaspersky.secure.connection",
    )

    /** Words in the app's name or category that indicate a forbidden kind of app. */
    private val DENIED_KEYWORDS = listOf(
        "browser", "vpn", "proxy", "tor ", "app store", "app market", "apk", "sideload",
        "device admin", "mdm", "adb", "root", "shizuku", "work profile", "dual app", "clone app",
        "app cloner", "parallel space",
    )

    /** @return a reason the app is forbidden, or null if the hard rules allow it. */
    fun violation(packageName: String, name: String, category: String = ""): String? {
        val pkg = packageName.trim()
        if (pkg in DENIED_PACKAGES) return "$pkg is on Wisephone's permanent denylist."
        DENIED_PREFIXES.firstOrNull { pkg.startsWith(it) }?.let {
            return "Apps from $it* (browsers, VPNs, stores) are permanently denied."
        }
        val haystack = " ${name.lowercase()} ${category.lowercase()} "
        DENIED_KEYWORDS.firstOrNull { haystack.contains(" $it") || haystack.contains("$it ") }?.let {
            return "Apps of type \"${it.trim()}\" are permanently denied (alternative browsers, app stores, " +
                "VPNs and tools that could modify device management)."
        }
        return null
    }
}
