package com.example.epsontest

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private val ACTION = "com.example.epsontest.USB_PERMISSION"
    private val PICK = 42
    private lateinit var usb: UsbManager
    private lateinit var out: TextView
    private var printer: UsbDevice? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dev = deviceFrom(intent)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (dev != null && granted) {
                probe(dev)
            } else {
                log("USB permission denied.")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun deviceFrom(i: Intent): UsbDevice? {
        return i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(24, 24, 24, 24)
        val btn = Button(this)
        btn.text = "1. Scan USB devices"
        btn.setOnClickListener { scan() }
        val send = Button(this)
        send.text = "2. Send .prn file to printer"
        send.setOnClickListener { pickFile() }
        out = TextView(this)
        out.textSize = 13f
        out.setTextIsSelectable(true)
        val sv = ScrollView(this)
        sv.addView(out)
        root.addView(btn)
        root.addView(send)
        root.addView(sv)
        setContentView(root)
        val f = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, f)
        }
        log("Plug the printer in with the OTG cable, switch it on, then tap Scan.")
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(receiver)
    }

    private fun log(s: String) {
        out.append(s + "\n")
    }

    private fun logUi(s: String) {
        runOnUiThread { log(s) }
    }

    private fun hex(d: UsbDevice): String {
        val name = runCatching { d.productName }.getOrNull() ?: "?"
        return "%s vid=0x%04X pid=0x%04X".format(name, d.vendorId, d.productId)
    }

    private fun scan() {
        out.text = ""
        val list = usb.deviceList.values
        if (list.isEmpty()) {
            log("No USB devices found. Check the OTG cable and that the printer is on.")
            return
        }
        for (d in list) {
            log("Device: " + hex(d))
            var isPrinter = d.vendorId == 0x04B8
            for (n in 0 until d.interfaceCount) {
                if (d.getInterface(n).interfaceClass == UsbConstants.USB_CLASS_PRINTER) isPrinter = true
            }
            if (!isPrinter) continue
            if (usb.hasPermission(d)) {
                probe(d)
            } else {
                val pi = PendingIntent.getBroadcast(
                    this, 0, Intent(ACTION).setPackage(packageName), PendingIntent.FLAG_MUTABLE
                )
                usb.requestPermission(d, pi)
            }
        }
    }

    private fun probe(d: UsbDevice) {
        printer = d
        log("--- Probing " + hex(d) + " ---")
        val conn = usb.openDevice(d)
        if (conn == null) {
            log("Could not open the device.")
            return
        }
        for (n in 0 until d.interfaceCount) {
            val i = d.getInterface(n)
            log("Interface ${i.id} alt=${i.alternateSetting} class=${i.interfaceClass} sub=${i.interfaceSubclass} proto=${i.interfaceProtocol}")
            for (e in 0 until i.endpointCount) {
                val ep = i.getEndpoint(e)
                val dir = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                log("   endpoint 0x%02X %s type=%d maxPacket=%d".format(ep.address, dir, ep.type, ep.maxPacketSize))
            }
            if (i.interfaceClass == UsbConstants.USB_CLASS_PRINTER) {
                val buf = ByteArray(1024)
                val r = conn.controlTransfer(0xA1, 0, 0, (i.id shl 8) or i.alternateSetting, buf, buf.size, 2000)
                if (r > 2) {
                    log("   IEEE1284 ID: " + String(buf, 2, r - 2, Charsets.ISO_8859_1))
                } else {
                    log("   Device ID request failed ($r)")
                }
            }
        }
        conn.close()
        log("Done. Now you can tap button 2 to send a .prn file.")
    }

    private fun pickFile() {
        if (printer == null) {
            log("Tap Scan first and allow USB access.")
            return
        }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == PICK && resultCode == RESULT_OK && uri != null) {
            log("Sending " + uri.lastPathSegment + " ...")
            Thread { sendJob(uri) }.start()
        }
    }

    private fun sendJob(uri: Uri) {
        val d = printer
        if (d == null) {
            logUi("Scan first.")
            return
        }
        val conn = usb.openDevice(d)
        if (conn == null) {
            logUi("Could not open the printer.")
            return
        }
        var intf: UsbInterface? = null
        var outEp: UsbEndpoint? = null
        var inEp: UsbEndpoint? = null
        for (n in 0 until d.interfaceCount) {
            val i = d.getInterface(n)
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
            logUi("No printer bulk OUT endpoint found.")
            conn.close()
            return
        }
        if (!conn.claimInterface(intf, true)) {
            logUi("Could not claim the printer interface.")
            conn.close()
            return
        }
        val running = AtomicBoolean(true)
        var reader: Thread? = null
        if (inEp != null) {
            val rep: UsbEndpoint = inEp
            reader = Thread {
                val b = ByteArray(maxOf(rep.maxPacketSize, 512))
                while (running.get()) {
                    conn.bulkTransfer(rep, b, b.size, 200)
                }
            }
            reader.start()
        }
        try {
            val ins = contentResolver.openInputStream(uri)
            if (ins == null) {
                logUi("Could not open the file.")
                return
            }
            val buf = ByteArray(16384)
            var total = 0L
            var nextReport = 2L * 1024 * 1024
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                var off = 0
                while (off < n) {
                    val chunk = if (off == 0) buf else buf.copyOfRange(off, n)
                    val w = conn.bulkTransfer(outEp, chunk, n - off, 15000)
                    if (w < 0) {
                        logUi("Send failed after " + total + " bytes.")
                        ins.close()
                        return
                    }
                    off += w
                }
                total += n
                if (total >= nextReport) {
                    logUi("  sent " + (total / 1024 / 1024) + " MB")
                    nextReport += 2L * 1024 * 1024
                }
            }
            ins.close()
            logUi("Finished: sent " + total + " bytes. The printer should start now.")
        } catch (e: Exception) {
            logUi("Error: " + e.message)
        } finally {
            running.set(false)
            reader?.join(500)
            conn.releaseInterface(intf)
            conn.close()
        }
    }
}

