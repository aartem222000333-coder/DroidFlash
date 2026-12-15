package com.example.otgflasher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.example.otgflasher.USB_PERMISSION"
    }

    private lateinit var usbManager: UsbManager

    private var tvUsbStatus: TextView? = null
    private var tvSelectedFile: TextView? = null
    private var tvLog: TextView? = null
    private var scrollContainer: ViewGroup? = null
    private var etPartition: EditText? = null
    private var etCommand: EditText? = null

    private var selectedImgFile: File? = null

    private val pickImgLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        Thread {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            val copied = copyUriToCache(uri)
            runOnUiThread {
                if (copied != null) {
                    selectedImgFile = copied
                    tvSelectedFile?.text = "${copied.name} (${copied.length() / 1024} KB)"
                    appendLog("Выбран образ: ${copied.absolutePath}")
                } else {
                    appendLog("Не удалось прочитать выбранный файл")
                }
            }
        }.start()
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (device != null) {
                        appendLog("USB разрешение для ${device.deviceName}: ${if (granted) "ОК" else "ОТКАЗАНО"}")
                    }
                    refreshUsbStatus()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    refreshUsbStatus()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        tvUsbStatus = findOptionalView<TextView>("tvUsbStatus")
        tvSelectedFile = findOptionalView<TextView>("tvSelectedFile")
        tvLog = findOptionalView<TextView>("tvLog")
        scrollContainer = findOptionalView<ScrollView>("scrollLog")
            ?: findOptionalView<NestedScrollView>("scrollLog")
            ?: (tvLog?.parent as? ViewGroup)

        etPartition = findOptionalView<EditText>("etPartition")
        etCommand = findOptionalView<EditText>("etCommand")

        findOptionalView<Button>("btnRequestUsb")?.setOnClickListener {
            requestUsbPermissionForFirstDevice()
        }
        findOptionalView<Button>("btnFastbootDevices")?.setOnClickListener {
            runCommand("fastboot devices")
        }
        findOptionalView<Button>("btnPickImg")?.setOnClickListener {
            pickImgLauncher.launch(arrayOf("*/*"))
        }
        findOptionalView<Button>("btnFlash")?.setOnClickListener {
            val partition = etPartition?.text?.toString()?.trim().orEmpty()
            val img = selectedImgFile
            if (partition.isEmpty()) {
                appendLog("Укажи имя раздела (например: boot)")
                return@setOnClickListener
            }
            if (img == null || !img.exists()) {
                appendLog("Сначала выбери .img файл")
                return@setOnClickListener
            }
            runCommand("fastboot flash $partition \"${img.absolutePath}\"")
        }
        findOptionalView<Button>("btnRunCmd")?.setOnClickListener {
            val cmd = etCommand?.text?.toString().orEmpty()
            if (cmd.isNotBlank()) runCommand(cmd)
        }
        findOptionalView<Button>("btnGetvarAll")?.setOnClickListener {
            runCommand("fastboot getvar all")
        }
        findOptionalView<Button>("btnReboot")?.setOnClickListener {
            runCommand("fastboot reboot")
        }
        findOptionalView<Button>("btnClearLog")?.setOnClickListener {
            tvLog?.text = ""
        }

        registerUsbReceiver()
        refreshUsbStatus()
        checkNativeLibs()
    }

    private inline fun <reified T : View> findOptionalView(idName: String): T? {
        val id = resources.getIdentifier(idName, "id", packageName)
        if (id == 0) return null
        return findViewById<View>(id) as? T
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            this,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun checkNativeLibs() {
        val dir = File(applicationInfo.nativeLibraryDir)
        val adbOk = File(dir, "libadb.so").exists()
        val fastbootOk = File(dir, "libfastboot.so").exists()
        appendLog("libadb.so: ${if (adbOk) "OK" else "НЕТ"} | libfastboot.so: ${if (fastbootOk) "OK" else "НЕТ"}")
        Thread {
            val rootOk = ShellExecutor.isRootAvailable()
            runOnUiThread {
                appendLog("root: ${if (rootOk) "OK" else "НЕТ"}")
            }
        }.start()
    }

    private fun refreshUsbStatus() {
        val device = usbManager.deviceList.values.firstOrNull()
        if (device == null) {
            tvUsbStatus?.text = "USB устройство не найдено"
            return
        }
        val hasPerm = usbManager.hasPermission(device)
        tvUsbStatus?.text = "VID:${device.vendorId} PID:${device.productId} | Доступ: ${if (hasPerm) "ОК" else "НЕТ"}"
    }

    private fun requestUsbPermissionForFirstDevice() {
        val device = usbManager.deviceList.values.firstOrNull()
        if (device == null) {
            appendLog("Подключи устройство по OTG")
            refreshUsbStatus()
            return
        }
        if (usbManager.hasPermission(device)) {
            refreshUsbStatus()
            return
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        val pendingIntent = PendingIntent.getBroadcast(this, 0, intent, flags)
        usbManager.requestPermission(device, pendingIntent)
    }

    private fun copyUriToCache(uri: Uri): File? {
        return try {
            val outFile = File(cacheDir, "flash_image.img")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            outFile
        } catch (_: Exception) {
            null
        }
    }

    private fun runCommand(command: String) {
        appendLog("$ $command")
        Thread {
            val res = ShellExecutor.execute(this, command)
            runOnUiThread {
                if (res.output.isNotEmpty()) {
                    appendLog(res.output)
                }
                appendLog("[exit code: ${res.exitCode}]")
            }
        }.start()
    }

    private fun appendLog(line: String) {
        val logView = tvLog ?: return
        if (logView.text.isNotEmpty()) {
            logView.append("\n")
        }
        logView.append(line)
        when (val container = scrollContainer) {
            is ScrollView -> container.post { container.fullScroll(ScrollView.FOCUS_DOWN) }
            is NestedScrollView -> container.post { container.fullScroll(View.FOCUS_DOWN) }
        }
    }
}
