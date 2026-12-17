package com.fable.localbloxd

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.EditText
import android.widget.Toast
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class DeviceLink(private val activity: Activity, private val view: () -> WebView?) {
    private val work = Executors.newSingleThreadExecutor()
    private val enabled = activity.packageName.contains(".wifi") && activity.checkSelfPermission(android.Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
    @Volatile private var pipe: LanPipe? = null
    @Volatile private var guest = false
    @Volatile private var connected = false
    private val generation = AtomicInteger()
    private val waiting = AtomicInteger()
    private var lastInvite = 0L
    private fun ui(action: () -> Unit) = activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) action() }
    private fun js(expr: String) { view()?.evaluateJavascript(expr, null) }
    private fun note(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    private fun wifi(): Inet4Address {
        val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        for (n in cm.allNetworks) {
            if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) continue
            val addr = cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull { it.isSiteLocalAddress }
            if (addr != null) return addr
        }
        error("No local Wi-Fi IPv4 address")
    }
    @JavascriptInterface fun canUseLAN() = enabled
    @JavascriptInterface fun isGuest() = guest
    @JavascriptInterface fun isConnected() = connected
    @JavascriptInterface fun transmit(data: String): Boolean {
        if (!connected || data.length > 700000) return false
        return runCatching { pipe?.send(Base64.decode(data, Base64.NO_WRAP)) == true }.getOrDefault(false)
    }
    @JavascriptInterface fun stop() { ui { disconnect() } }
    @JavascriptInterface fun invite() { ui {
        if (enabled && System.currentTimeMillis() - lastInvite > 3000L) {
            lastInvite = System.currentTimeMillis()
            AlertDialog.Builder(activity).setTitle("Invite one player over Wi-Fi?").setMessage("Anyone with the link can join and edit this local world. Share it only with someone you trust.").setPositiveButton("Share") { _,_ -> host() }.setNegativeButton("Cancel", null).show()
        }
    } }
    @JavascriptInterface fun loadIssue() { ui { note("Client still loading. Press Back for device options. No world join confirmed.") } }
    fun disconnect() {
        generation.incrementAndGet(); val old = pipe; pipe = null; guest = false; connected = false; old?.close()
        js("window.DeviceRoom?.state('solo')")
    }
    private fun start(invite: LanPipe.Invite?) {
        if (!enabled) { note("This is the strict offline build."); return }
        disconnect(); val gen = generation.get(); guest = invite != null
        js(if (guest) "window.DeviceRoom?.state('guest')" else "window.DeviceRoom?.state('host')")
        val endpoint = LanPipe(object : LanPipe.Events {
            override fun state(state: String) { ui {
                if (generation.get() == gen) {
                    connected = state == "connected"
                    if (connected) {
                        js("window.DeviceRoom?.state('connected')")
                        note(if (guest) "Wi-Fi link connected. Open the host's game mode to enter the room." else "Device connected. Waiting for room join.")
                    } else {
                        js("window.DeviceRoom?.state('closed')"); pipe = null
                        note("Wi-Fi link closed or expired. Use Back to return to offline mode.")
                    }
                }
            } }
            override fun receive(data: ByteArray) {
                if (generation.get() != gen) return
                if (waiting.addAndGet(data.size) > 4*1024*1024) { waiting.addAndGet(-data.size); pipe?.close(); return }
                val encoded = Base64.encodeToString(data, Base64.NO_WRAP)
                ui {
                    waiting.addAndGet(-data.size)
                    if (generation.get() == gen) js("window.deviceReceive?.('$encoded')")
                }
            }
        })
        pipe = endpoint
        work.execute {
            try {
                val addr = wifi()
                if (invite != null) endpoint.join(addr, invite) else {
                    val link = endpoint.host(addr).link()
                    ui { if (generation.get() == gen) {
                        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link) }
                        activity.startActivity(Intent.createChooser(intent, "Wi-Fi invitation · 5 minutes"))
                    } }
                }
            } catch (e: Exception) { endpoint.close(); ui { if (generation.get() == gen) note("Could not open a private Wi-Fi link. Check the network and try again.") } }
        }
    }
    private fun host() {
        view()?.evaluateJavascript("window.DeviceRoom?.canHost()===true") { ok ->
            if (ok == "true") start(null) else note("Enter a local world before sharing.")
        }
    }
    fun offer(link: String) {
        if (!enabled) return
        val ticket = runCatching { LanPipe.Invite.parse(link.trim()) }.getOrNull()
        if (ticket == null) { note("Invalid or expired Wi-Fi invitation."); return }
        AlertDialog.Builder(activity).setTitle("Join ${ticket.host()}?").setMessage("Your local name and game actions will be sent to this host. Use only trusted Wi-Fi invitations. This leaves the current world.")
            .setNegativeButton("Cancel", null).setPositiveButton("Join") { _, _ ->
                view()?.evaluateJavascript("window.DeviceRoom?.save()") {
                    start(ticket); view()?.loadUrl("https://bloxd.io/")
                }
            }.show()
    }
    private var panel: AlertDialog? = null
    private fun show(d: AlertDialog) {
        panel?.dismiss()
        panel = d
        d.setOnDismissListener { if (panel === d) panel = null }
        d.show()
    }
    private fun profile() {
        val box = EditText(activity).apply {
            setSingleLine(true); setText(NativeBloxdBridge.persistedPlayerName); selectAll()
            hint = "Player name"; contentDescription = "Local player name"
        }
        val d = AlertDialog.Builder(activity).setTitle("Local profile")
            .setMessage("This name is saved on this device. Up to 64 characters.")
            .setView(box).setPositiveButton("Save",null).setNegativeButton("Cancel",null).create()
        show(d)
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val raw = box.text.toString()
            if (raw.isEmpty() || raw.codePointCount(0,raw.length) > 64) {
                box.error = "Enter 1 to 64 characters"; return@setOnClickListener
            }
            if (NativeBloxdBridge.updatePlayerName(activity,raw) == null) {
                box.error = "Could not save name"; return@setOnClickListener
            }
            d.dismiss()
            view()?.evaluateJavascript("window.__fableSetPlayerName?.(window.FableLocalNative.getPlayerName());location.pathname==='/' && !window.DeviceRoom?.canHost()") { idle ->
                if (idle == "true" && !guest && !connected) view()?.reload() else note("Name saved on this device")
            }
        }
    }
    @JavascriptInterface fun localAction(action: String?) {
        if (action == null || action.length > 24) return
        ui {
            if (panel?.isShowing == true) return@ui
            when (action) {
                "profile" -> profile()
                "settings" -> deviceSettings()
                "friends" -> if (enabled) menu { } else explain("Play with friends", "Use the Wi-Fi edition on both phones for local invitations. This edition is offline.")
                "login" -> explain("Local account", "Online sign-in is unavailable. Use a profile stored on this device.", true)
                "studio" -> explain("Studio", "The Studio editor is not included in the December pack.")
                "published" -> explain("Published games", "The live catalogue needs Internet. Your current screen is still open.")
                "store" -> explain("Store", "Purchases and account balances are not available offline.")
                "document", "external", "unavailable" -> explain("Offline link", "This page is not available locally. Your current screen is still open.")
            }
        }
    }
    private fun explain(title: String, message: String, edit: Boolean = false) {
        val d = AlertDialog.Builder(activity).setTitle(title).setMessage(message).setNegativeButton("Close", null)
        if (edit) d.setPositiveButton("Local profile") { _, _ -> profile() }
        show(d.create())
    }
    private fun deviceSettings() {
        val options = arrayOf("Edit local profile", "Keep screen on", "Allow screen timeout")
        show(AlertDialog.Builder(activity).setTitle("Device settings").setItems(options) { _, i ->
            if (i == 0) profile() else {
                activity.getSharedPreferences("local_display", Context.MODE_PRIVATE).edit().putBoolean("keep", i == 1).apply()
                view()?.keepScreenOn = (i == 1)
                note(if (i == 1) "Screen stays on while playing" else "Screen timeout restored")
            }
        }.setNegativeButton("Close",null).create())
    }
    fun menu(back: () -> Unit) {
        val choices = if (enabled) arrayOf("Back / exit", "Local name", "Device settings", "Room check", "Share current world", "Paste Wi-Fi invite", "Disconnect and return home", "Retry original client") else arrayOf("Back / exit", "Local name", "Device settings", "Room check", "Retry original client")
        AlertDialog.Builder(activity).setTitle("On this device").setItems(choices) { _,index ->
            when (choices[index]) {
                "Back / exit" -> back()
                "Room check" -> view()?.evaluateJavascript("JSON.stringify({module:!!window.__fableRuntimeStats?.moduleLoaded,room:window.__localRoomStatus?.() ?? null})") { data ->
                    val parsed = runCatching { org.json.JSONObject(org.json.JSONTokener(data).nextValue() as String) }.getOrNull()
                    val state = parsed?.optJSONObject("room")
                    val lines = listOf(
                        "Client module loaded: ${parsed?.optBoolean("module") == true}",
                        "Room acknowledged: ${state?.optBoolean("roomAccepted") == true}",
                        "Terrain chunks sent: ${state?.optInt("sentChunks") ?: 0}",
                        "Generation failure: ${state?.optBoolean("generationError") == true}",
                        "Unsupported room messages: ${state?.optJSONArray("withheld") ?: "none reported"}",
                        "Unrecognized client requests: ${state?.optInt("unsupportedRequests") ?: 0}",
                        "These are server counts, not proof of gameplay."
                    )
                    if (!activity.isFinishing && !activity.isDestroyed) AlertDialog.Builder(activity).setTitle("Local room status").setMessage(lines.joinToString("\n")).setPositiveButton("OK", null).show()
                }
                "Local name" -> profile()
                "Device settings" -> deviceSettings()
                "Share current world" -> invite()
                "Paste Wi-Fi invite" -> {
                    val box = EditText(activity).apply { hint = "bloxd-local://join/…"; setSingleLine(true) }
                    AlertDialog.Builder(activity).setView(box).setPositiveButton("Review") { _, _ -> offer(box.text.toString()) }.setNegativeButton("Cancel",null).show()
                }
                else -> { disconnect(); view()?.loadUrl("https://bloxd.io/") }
            }
        }.setNegativeButton("Cancel",null).show()
    }
    fun close() { panel?.dismiss(); generation.incrementAndGet(); pipe?.close(); work.shutdownNow() }
}
