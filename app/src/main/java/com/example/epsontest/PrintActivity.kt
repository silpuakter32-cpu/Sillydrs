package com.example.epsontest

import android.app.Activity
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class PrintActivity4 : Activity() {
    private lateinit var web: WebView
    private var chooser: ValueCallback<Array<Uri>>? = null
    private val CHOOSE = 7
    private val TERMUX_PERM = "com.termux.permission.RUN_COMMAND"
    private val TERMUX_BIN = "/data/data/com.termux/files/usr/bin"
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                cb: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                chooser?.onReceiveValue(null)
                chooser = cb
                val i = Intent(Intent.ACTION_GET_CONTENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "image/*"
                return try {
                    startActivityForResult(i, CHOOSE)
                    true
                } catch (e: Exception) {
                    chooser = null
                    false
                }
            }
        }
        val page = assets.list("")?.filter { it.startsWith("epsonprint") && it.endsWith(".html") }
            ?.maxByOrNull { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 } ?: "epsonprint3.html"
        web.loadUrl("file:///android_asset/" + page)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CHOOSE) {
            val r = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            chooser?.onReceiveValue(r)
            chooser = null
        }
    }

    private fun status(s: String) {
        runOnUiThread {
            web.evaluateJavascript("window.onNative && onNative(" + JSONObject.quote(s) + ")", null)
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun save(b64: String, name: String, mime: String): String {
            return try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues()
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name)
                    v.put(MediaStore.Downloads.MIME_TYPE, mime)
                    v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                    if (uri == null) {
                        "Could not create the file."
                    } else {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        "Saved to Downloads: " + name
                    }
                } else {
                    val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                    f.writeBytes(bytes)
                    "Saved to " + f.absolutePath
                }
            } catch (e: Exception) {
                "Save failed: " + e.message
            }
        }

        @JavascriptInterface
        fun sharePhoto(b64: String, target: String, prompt: String): String {
            return try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("prompt", prompt))
                val v = ContentValues()
                v.put(MediaStore.Images.Media.DISPLAY_NAME, "studio_input_" + System.currentTimeMillis() + ".jpg")
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EpsonPrint")
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                if (uri == null) {
                    "Could not prepare the photo."
                } else {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    val i = Intent(Intent.ACTION_SEND)
                    i.type = "image/jpeg"
                    i.putExtra(Intent.EXTRA_STREAM, uri)
                    i.putExtra(Intent.EXTRA_TEXT, prompt)
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val pkg = if (target == "chatgpt") "com.openai.chatgpt" else "com.google.android.apps.bard"
                    var direct = false
                    if (packageManager.getLaunchIntentForPackage(pkg) != null) {
                        i.setPackage(pkg)
                        direct = true
                    }
                    runOnUiThread { startActivity(if (direct) i else Intent.createChooser(i, "Send photo to")) }
                    if (direct) "Prompt copied. In the app, long-press the message box, tap Paste, and send."
                    else "That app was not found, so pick it from the list. The prompt is copied: long-press the message box and tap Paste."
                }
            } catch (e: Exception) {
                "Could not share: " + e.message
            }
        }

        @JavascriptInterface
        fun latestImage(sinceMs: Double): String {
            return try {
                if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                    runOnUiThread {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + packageName))
                        )
                    }
                    return "ERR:Switch ON 'Allow access to all files' for this app, come back, and tap again."
                }
                val since = sinceMs.toLong() - 60000
                var best: File? = null
                for (r in listOf("Download", "Pictures", "DCIM")) {
                    val root = File("/sdcard/" + r)
                    if (!root.exists()) continue
                    for (f in root.walkTopDown().maxDepth(3)) {
                        if (!f.isFile) continue
                        val n = f.name.lowercase()
                        if (!(n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp"))) continue
                        if (f.path.contains("EpsonPrint")) continue
                        if (f.lastModified() < since) continue
                        if (best == null || f.lastModified() > best.lastModified()) best = f
                    }
                }
                if (best == null) {
                    "ERR:No new image found yet. Save the result image to your phone first, then tap again."
                } else {
                    val n = best.name.lowercase()
                    val mime = if (n.endsWith(".png")) "image/png" else if (n.endsWith(".webp")) "image/webp" else "image/jpeg"
                    "OK:" + mime + ";" + Base64.encodeToString(best.readBytes(), Base64.NO_WRAP)
                }
            } catch (e: Exception) {
                "ERR:" + e.message
            }
        }

        @JavascriptInterface
        fun printJob(b64: String, paper: String, media: String, q: String): String {
            if (busy) return "Already working. Please wait."
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                runOnUiThread {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + packageName))
                    )
                }
                return "Switch ON 'Allow access to all files' for this app, come back, and tap PRINT NOW again."
            }
            if (checkSelfPermission(TERMUX_PERM) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(TERMUX_PERM), 9) }
                return "Allow 'Run commands in Termux', then tap PRINT NOW again."
            }
            busy = true
            Thread {
                try {
                    pipeline(b64, paper, media, q)
                } catch (e: Exception) {
                    status("Error: " + e.message)
                } finally {
                    busy = false
                }
            }.start()
            return "Working..."
        }
    }

    private fun pipeline(b64: String, paper: String, media: String, q: String) {
        val dir = File("/sdcard/Download/EpsonPrint")
        dir.mkdirs()
        val prn = File(dir, "page.prn")
        File(dir, "done").delete()
        File(dir, "fail").delete()
        prn.delete()
        status("1/3 Saving page...")
        File(dir, "page.jpg").writeBytes(Base64.decode(b64, Base64.DEFAULT))
        status("2/3 Converting with Epson driver...")
        val home = "/data/data/com.termux/files/home"
        val d = dir.absolutePath
        val cmd = "TMPDIR=/data/data/com.termux/files/usr/tmp " + TERMUX_BIN + "/python " + home + "/L3210-local/mkprn_local.py " +
            d + "/page.jpg --out " + d + "/page.prn --paper " + paper + " --media " + media + " --quality " + q +
            " && touch " + d + "/done || touch " + d + "/fail"
        val i = Intent("com.termux.RUN_COMMAND")
        i.setClassName("com.termux", "com.termux.app.RunCommandService")
        i.putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BIN + "/sh")
        i.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", cmd))
        i.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
        i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        try {
            startForegroundService(i)
        } catch (e: Exception) {
            status("Termux did not accept the command: " + e.message + ". Open Termux and check the one-time setup.")
            return
        }
        var sec = 0
        while (!File(dir, "done").exists() && !File(dir, "fail").exists()) {
            Thread.sleep(1000)
            sec++
            if (sec % 2 == 0) status("2/3 Converting with Epson driver... " + sec + " s")
            if (sec == 60 && !prn.exists()) {
                status("Still waiting for Termux (60 s). Open Termux once, make sure it allows other apps, then try again.")
            }
            if (sec > 900) {
                status("Timed out after 15 minutes.")
                return
            }
        }
        if (File(dir, "fail").exists()) {
            status("Conversion failed. Open Termux and run the Epson test again; send Claude the text it shows.")
            return
        }
        if (sendFile(prn)) {
            status("Done! The printer should start now. Let the sheet dry before touching it.")
        }
    }

    private fun sendFile(f: File): Boolean {
        status("3/3 Connecting to the printer...")
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        var dev: UsbDevice? = null
        for (d in usb.deviceList.values) {
            if (d.vendorId == 0x04B8) dev = d
        }
        if (dev == null) {
            status("Printer not found. Plug in the OTG cable, switch the printer on, then tap PRINT NOW again.")
            return false
        }
        if (!usb.hasPermission(dev)) {
            val pi = PendingIntent.getBroadcast(
                this, 0, Intent("com.example.epsontest.USB_PERMISSION").setPackage(packageName), PendingIntent.FLAG_MUTABLE
            )
            usb.requestPermission(dev, pi)
            var w = 0
            while (!usb.hasPermission(dev) && w < 60) {
                Thread.sleep(1000)
                w++
            }
            if (!usb.hasPermission(dev)) {
                status("USB permission was not given. Tap PRINT NOW again and choose OK.")
                return false
            }
        }
        val conn = usb.openDevice(dev)
        if (conn == null) {
            status("Could not open the printer.")
            return false
        }
        var intf: UsbInterface? = null
        var outEp: UsbEndpoint? = null
        var inEp: UsbEndpoint? = null
        for (n in 0 until dev.interfaceCount) {
            val i = dev.getInterface(n)
            if (i.interfaceClass != UsbConstants.USB_CLASS_PRINTER) continue
            var o: UsbEndpoint? = null
            var inn: UsbEndpoint? = null
            for (e in 0 until i.endpointCount) {
                val ep = i.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_OUT) {
                        o = ep
                    } else {
                        inn = ep
                    }
                }
            }
            if (o != null) {
                intf = i
                outEp = o
                inEp = inn
                break
            }
        }
        if (intf == null || outEp == null) {
            status("No printer data connection found.")
            conn.close()
            return false
        }
        if (!conn.claimInterface(intf, true)) {
            status("Could not claim the printer.")
            conn.close()
            return false
        }
        val running = AtomicBoolean(true)
        var reader: Thread? = null
        val rep: UsbEndpoint? = inEp
        if (rep != null) {
            reader = Thread {
                val b = ByteArray(maxOf(rep.maxPacketSize, 512))
                while (running.get()) {
                    conn.bulkTransfer(rep, b, b.size, 200)
                }
            }
            reader.start()
        }
        var ok = false
        try {
            val len = f.length()
            val buf = ByteArray(16384)
            var total = 0L
            var next = 1024L * 1024
            f.inputStream().use { s ->
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    var off = 0
                    while (off < n) {
                        val chunk = if (off == 0) buf else buf.copyOfRange(off, n)
                        val w = conn.bulkTransfer(outEp, chunk, n - off, 15000)
                        if (w < 0) {
                            status("Sending failed after " + total + " bytes. Switch the printer off and on, then try again.")
                            return false
                        }
                        off += w
                    }
                    total += n
                    if (total >= next) {
                        status("3/3 Sending to printer... " + (total / 1048576) + " of " + (len / 1048576) + " MB")
                        next += 1024L * 1024
                    }
                }
            }
            ok = true
        } catch (e: Exception) {
            status("Error while sending: " + e.message)
        } finally {
            running.set(false)
            reader?.join(500)
            conn.releaseInterface(intf)
            conn.close()
        }
        return ok
    }
}
