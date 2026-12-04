package com.hp.m1132print

import android.app.PendingIntent
import android.content.*
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.hardware.usb.*
import android.os.Build
import android.print.*
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import java.io.*

class M1132PrintService : PrintService() {
    companion object {
        init { System.loadLibrary("m1132driver") }
        private const val ACTION_USB_PERMISSION = "com.hp.m1132print.USB_PERMISSION"
        private const val VENDOR_ID = 0x03f0
        private const val PRODUCT_ID = 0x042a
    }
    external fun convertPbmToXqx(pbmPath: String, xqxPath: String): Int

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
                val hpDevice = usbManager.deviceList.values.find { it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID }
                if (hpDevice != null) {
                    val printerId = generatePrinterId("hp_m1132_otg")
                    val caps = PrinterCapabilitiesInfo.Builder(printerId)
                        .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                        .addResolution(PrintAttributes.Resolution("600dpi", "600 DPI", 600, 600), true)
                        .setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_MONOCHROME)
                        .build()
                    addPrinters(listOf(PrinterInfo.Builder(printerId, "HP LaserJet M1132 (OTG)", PrinterInfo.STATUS_IDLE).setCapabilities(caps).build()))
                }
            }
            override fun onStopPrinterDiscovery() {}
            override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}
            override fun onStartPrinterStateTracking(printerId: PrinterId) {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) {}
            override fun onDestroy() {}
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) { printJob.cancel() }

    override fun onPrintJobQueued(printJob: PrintJob) {
        printJob.start()
        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usbManager.deviceList.values.find { it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID }
        if (device == null) { printJob.fail("HP M1132 bagli degil"); return }

        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION), flags)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    unregisterReceiver(this)
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) processAndSend(printJob, usbManager, device)
                    else printJob.fail("USB izni reddedildi")
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(receiver, IntentFilter(ACTION_USB_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver, IntentFilter(ACTION_USB_PERMISSION))
            usbManager.requestPermission(device, pi)
        } else {
            processAndSend(printJob, usbManager, device)
        }
    }

    private fun processAndSend(printJob: PrintJob, usbManager: UsbManager, device: UsbDevice) {
        Thread {
            try {
                val pfd = printJob.document.data ?: run { printJob.fail("Belge okunamadi"); return@Thread }
                val renderer = PdfRenderer(pfd)
                val pbmFile = File(cacheDir, "page.pbm")
                val xqxFile = File(cacheDir, "page.xqx")
                val page = renderer.openPage(0)
                val bitmap = Bitmap.createBitmap(4960, 7016, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                page.close()
                renderer.close()

                writeBitmapToPbm(bitmap, pbmFile)
                bitmap.recycle()

                if (convertPbmToXqx(pbmFile.absolutePath, xqxFile.absolutePath) != 0 || !xqxFile.exists()) {
                    printJob.fail("XQX donusumu basarisiz"); return@Thread
                }
                sendToUsbPrinter(usbManager, device, xqxFile.readBytes())
                printJob.complete()
            } catch (e: Exception) { printJob.fail("Hata: ${e.message}") }
        }.start()
    }

    private fun writeBitmapToPbm(bitmap: Bitmap, file: File) {
        val w = bitmap.width; val h = bitmap.height; val rowBytes = (w + 7) / 8; val pixels = IntArray(w)
        FileOutputStream(file).use { out ->
            out.write("P4\n$w $h\n".toByteArray())
            val rowBuffer = ByteArray(rowBytes)
            for (y in 0 until h) {
                bitmap.getPixels(pixels, 0, w, 0, y, w, 1)
                rowBuffer.fill(0)
                for (x in 0 until w) {
                    val c = pixels[x]
                    if ((Color.red(c) * 0.299 + Color.green(c) * 0.587 + Color.blue(c) * 0.114) < 128) {
                        rowBuffer[x shr 3] = (rowBuffer[x shr 3].toInt() or (1 shl (7 - (x and 7)))).toByte()
                    }
                }
                out.write(rowBuffer)
            }
        }
    }

    private fun sendToUsbPrinter(usbManager: UsbManager, device: UsbDevice, data: ByteArray) {
        val conn = usbManager.openDevice(device) ?: throw Exception("USB acilamadi")
        var intf = device.getInterface(0)
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_PRINTER) { intf = device.getInterface(i); break }
        }
        conn.claimInterface(intf, true)
        var outEp = intf.getEndpoint(0)
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.direction == UsbConstants.USB_DIR_OUT && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) { outEp = ep; break }
        }
        try {
            val fw = assets.list("")?.firstOrNull { it.startsWith("sihpP1100") }
            if (fw != null) { sendChunked(conn, outEp, assets.open(fw).readBytes()); Thread.sleep(1500) }
        } catch (_: Exception) {}
        sendChunked(conn, outEp, data)
        conn.releaseInterface(intf)
        conn.close()
    }

    private fun sendChunked(conn: UsbDeviceConnection, ep: UsbEndpoint, bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(16384, bytes.size - offset)
            if (conn.bulkTransfer(ep, bytes.copyOfRange(offset, offset + len), len, 5000) < 0) throw Exception("USB aktarim hatasi")
            offset += len
        }
    }
}
