package com.fable.localbloxd

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.TextView
import android.view.Gravity
import java.io.File
import java.util.concurrent.Executors

class ClientSetup(private val host: Activity, private val ready: (ClientPack) -> Unit) {
    private val io = Executors.newSingleThreadExecutor()
    private val folder = host.noBackupFilesDir
    private var pack: ClientPack? = null
    private var closed = false
    fun load(uri: Uri? = null) {
        val text = TextView(host).apply {
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            textSize = 18f
            text = "Checking December client on this device…"
        }
        host.setContentView(text)
        io.execute {
            val attempt = runCatching {
                if (uri != null) {
                    require(uri.scheme == "content")
                    requireNotNull(host.contentResolver.openInputStream(uri)).use { ClientPack.install(folder, it) }
                } else if (!File(folder, ClientPack.NAME).exists()) {
                    host.assets.open(ClientPack.NAME).use { ClientPack.install(folder, it) }
                }
                ClientPack(folder)
            }
            host.runOnUiThread {
                val checked = attempt.getOrNull()
                if (closed || host.isDestroyed || host.isFinishing) {
                    checked?.close()
                } else if (checked == null) {
                    text.text = "Client pack required"
                    val prefix = if (uri == null) "" else "That file did not pass verification. The previous pack was not replaced.\n\n"
                    AlertDialog.Builder(host).setTitle("Open December-client.zip")
                        .setMessage(prefix + "Choose the supplied December-client.zip from Downloads. It will be verified and stored privately for offline use. Do not select either original snapshot part.")
                        .setPositiveButton("Choose ZIP") { _, _ ->
                            val open = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                            host.startActivityForResult(open, 151)
                        }.setNegativeButton("Exit") { _, _ -> host.finish() }.setCancelable(false).show()
                } else {
                    pack = checked
                    ready(checked)
                }
            }
        }
    }
    fun close() { closed = true; io.shutdownNow(); pack?.close() }
}
