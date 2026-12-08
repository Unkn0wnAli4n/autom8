package dev.autom8.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings

/**
 * VPN state, and switching VPN apps that accept commands from other apps (WireGuard, Tailscale, OpenVPN for Android).
 * Android has no API to switch another app's VPN, so other apps go through their screen (assets/lib/vpn.lua).
 */
object Vpn {
    const val WIREGUARD = "com.wireguard.android"
    const val TAILSCALE = "com.tailscale.ipn"
    const val OPENVPN = "de.blinkt.openvpn"
    private const val WIREGUARD_PERMISSION = "com.wireguard.android.permission.CONTROL_TUNNELS"

    /** {connected, interface, alwaysOn (the always-on VPN app, if set), lockdown, validated}. */
    fun status(context: Context): Map<String, Any?> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val vpn = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        val caps = vpn?.let { cm.getNetworkCapabilities(it) }
        val always = runCatching { Settings.Secure.getString(context.contentResolver, "always_on_vpn_app") }.getOrNull()?.takeIf { it.isNotBlank() }
        val lockdown = runCatching { Settings.Secure.getInt(context.contentResolver, "always_on_vpn_lockdown", 0) == 1 }.getOrDefault(false)
        return mapOf(
            "connected" to (vpn != null),
            "interface" to vpn?.let { cm.getLinkProperties(it)?.interfaceName },
            "validated" to (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true),
            "alwaysOn" to always, "lockdown" to lockdown,
        )
    }

    /** Which built-in command set handles this app (package or name), or null. */
    fun kind(app: String): String? = when (app.lowercase().replace(" ", "")) {
        WIREGUARD, "wireguard" -> WIREGUARD
        TAILSCALE, "tailscale" -> TAILSCALE
        OPENVPN, "openvpn", "openvpnforandroid" -> OPENVPN
        else -> null
    }

    /** Sends a connect / disconnect command to a supported VPN app. [profile]: WireGuard tunnel or OpenVPN profile name. */
    fun send(context: Context, app: String, up: Boolean, profile: String?): Map<String, Any?> {
        val pkg = kind(app) ?: error("$app doesn't accept commands from other apps. Use vpn.connect, which works through its screen.")
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.getOrNull() ?: error("$app isn't installed")
        when (pkg) {
            WIREGUARD -> {
                require(!profile.isNullOrBlank()) { "WireGuard needs the tunnel's name: profile = \"home\"" }
                check(context.checkSelfPermission(WIREGUARD_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
                    "Let Autom8 control WireGuard: Android Settings → Apps → Autom8 → Permissions → Additional permissions → Control WireGuard tunnels, and in WireGuard's settings turn on \"Allow remote control apps\"."
                }
                context.sendBroadcast(Intent(if (up) "com.wireguard.android.action.SET_TUNNEL_UP" else "com.wireguard.android.action.SET_TUNNEL_DOWN")
                    .setPackage(WIREGUARD).putExtra("tunnel", profile))
            }
            TAILSCALE -> context.sendBroadcast(Intent(if (up) "com.tailscale.ipn.CONNECT_VPN" else "com.tailscale.ipn.DISCONNECT_VPN")
                .setComponent(ComponentName(TAILSCALE, "com.tailscale.ipn.IPNReceiver")))
            OPENVPN -> {
                val i = if (up) {
                    require(!profile.isNullOrBlank()) { "OpenVPN needs the profile's name: profile = \"work\"" }
                    Intent(Intent.ACTION_MAIN).setComponent(ComponentName(OPENVPN, "de.blinkt.openvpn.api.ConnectVPN")).putExtra("de.blinkt.openvpn.api.profileName", profile)
                } else Intent(Intent.ACTION_MAIN).setComponent(ComponentName(OPENVPN, "de.blinkt.openvpn.api.DisconnectVPN"))
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return mapOf("sent" to true, "app" to pkg)
    }

    fun openSettings(context: Context) { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
