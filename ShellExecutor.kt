package com.example.otgflasher

import android.content.Context
import java.io.File

object ShellExecutor {

    data class CmdResult(
        val exitCode: Int,
        val output: String
    )

    fun isRootAvailable(): Boolean {
        return try {
            val p = ProcessBuilder("su", "-c", "id -u")
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().use { it.readText().trim() }
            p.waitFor() == 0 && out == "0"
        } catch (_: Exception) {
            false
        }
    }

    fun execute(context: Context, command: String): CmdResult {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return CmdResult(0, "")

        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val resolvedCmd = resolveToolPaths(trimmed, nativeLibDir)

        val envPrefix =
            "export LD_LIBRARY_PATH=\"$nativeLibDir:\$LD_LIBRARY_PATH\"; " +
            "export PATH=\"$nativeLibDir:\$PATH\"; " +
            "export HOME=\"${context.filesDir.absolutePath}\"; " +
            "export TMPDIR=\"${context.cacheDir.absolutePath}\"; "

        val builder = if (isRootAvailable()) {
            ProcessBuilder("su", "-c", envPrefix + resolvedCmd)
        } else {
            ProcessBuilder("sh", "-c", envPrefix + resolvedCmd)
        }

        return try {
            val process = builder
                .directory(File(context.filesDir.absolutePath))
                .redirectErrorStream(true)
                .start()

            val text = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            CmdResult(code, text.trimEnd())
        } catch (e: Exception) {
            CmdResult(-1, "Ошибка выполнения: ${e.message ?: e.javaClass.simpleName}")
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
