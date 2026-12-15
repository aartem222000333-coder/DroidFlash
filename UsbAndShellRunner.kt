package com.example.otgflasher

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

data class ConnectedUsbInfo(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean
)

class UsbAndShellRunner(private val context: Context) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.example.otgflasher.USB_PERMISSION"
    }

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun getConnectedDevices(): List<ConnectedUsbInfo> {
        return usbManager.deviceList.values.map { device ->
            ConnectedUsbInfo(
                deviceName = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                hasPermission = usbManager.hasPermission(device)
            )
        }
    }

    fun requestPermissionForFirstDevice(): String {
        val device = usbManager.deviceList.values.firstOrNull()
            ?: return "USB устройство не найдено"

        if (usbManager.hasPermission(device)) {
            return "Доступ к USB уже выдан (${device.deviceName})"
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }

        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, flags)
        usbManager.requestPermission(device, pendingIntent)
        return "Запрошено разрешение для ${device.deviceName}"
    }

    fun isRootAvailable(): Boolean {
        return try {
            val process = ProcessBuilder("su", "-c", "id -u")
                .redirectErrorStream(true)
                .start()
            val out = process.inputStream.bufferedReader().use { it.readText().trim() }
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return false
            }
            process.exitValue() == 0 && out == "0"
        } catch (_: Exception) {
            false
        }
    }

    suspend fun runCommand(
        command: String,
        timeoutMillis: Long = 20_000L,
        onLine: suspend (String) -> Unit
    ): Int {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return 0

        return try {
            val nativeLibDir = context.applicationInfo.nativeLibraryDir
            val resolvedCmd = resolveToolPaths(trimmed, nativeLibDir)
            val useRoot = withContext(Dispatchers.IO) { isRootAvailable() }

            val envPrefix =
                "export LD_LIBRARY_PATH=\"$nativeLibDir:\$LD_LIBRARY_PATH\"; " +
                "export PATH=\"$nativeLibDir:\$PATH\"; " +
                "export HOME=\"${context.filesDir.absolutePath}\"; " +
                "export TMPDIR=\"${context.cacheDir.absolutePath}\"; "

            val builder = if (useRoot) {
                ProcessBuilder("su", "-c", envPrefix + resolvedCmd)
            } else {
                ProcessBuilder("sh", "-c", envPrefix + resolvedCmd)
            }.apply {
                directory(File(context.filesDir.absolutePath))
                redirectErrorStream(true)
            }

            withContext(Dispatchers.IO) {
                val process = builder.start()
                val finished = withTimeoutOrNull(timeoutMillis) {
                    process.inputStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val currentLine = line ?: continue
                            withContext(Dispatchers.Main) {
                                onLine(currentLine)
                            }
                        }
                    }
                    process.waitFor()
                    true
                }

                if (finished == null) {
                    process.destroyForcibly()
                    withContext(Dispatchers.Main) {
                        onLine("[Таймаут ${timeoutMillis / 1000}с: процесс принудительно остановлен]")
                    }
                    124
                } else {
                    val code = process.exitValue()
                    withContext(Dispatchers.Main) {
                        onLine("[exit code: $code]")
                    }
                    code
                }
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                onLine("[ERROR] ${e.message ?: e.javaClass.simpleName}")
            }
            -1
        }
    }

    private fun resolveToolPaths(cmd: String, nativeLibDir: String): String {
        val fastbootPath = "$nativeLibDir/libfastboot.so"
        val adbPath = "$nativeLibDir/libadb.so"

        return cmd
            .replace(Regex("""(^|\s)fastboot(?=\s|$)""")) { "${it.groupValues[1]}$fastbootPath" }
            .replace(Regex("""(^|\s)adb(?=\s|$)""")) { "${it.groupValues[1]}$adbPath" }
    }
}
