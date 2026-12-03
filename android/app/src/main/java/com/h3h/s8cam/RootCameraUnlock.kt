package com.h3h.s8cam

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object RootCameraUnlock {
    private const val PROP = "vendor.camera.aux.packagelist"

    data class Result(val ok: Boolean, val message: String)

    private class Out(val code: Int, val text: String)

    private fun suOnce(command: String, timeoutSec: Long, interactive: Boolean): Out? = try {
        val p = if (interactive) ProcessBuilder("su").redirectErrorStream(true).start()
                else ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (interactive) {
            p.outputStream.bufferedWriter().use { w -> w.write(command); w.write("\nexit\n") }
        }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            null
        } else {
            Out(p.exitValue(), p.inputStream.bufferedReader().readText())
        }
    } catch (_: Exception) {
        null
    }

    private fun su(command: String, timeoutSec: Long = 15): Out? {
        val first = suOnce(command, timeoutSec, false)
        if (first != null && first.code != 0 && first.text.contains("denied", ignoreCase = true)) {
            val second = suOnce(command, timeoutSec, true)
            if (second != null) return second
        }
        return first
    }

    fun run(context: Context): Result {
        val ru = context.resources.configuration.locales[0].language == "ru"
        fun t(r: String, e: String) = if (ru) r else e

        val id = su("id", 30)
            ?: return Result(false, t("Нет ответа от su: root не выдан или не установлен.", "No answer from su: root not granted or not installed."))
        if (!id.text.contains("uid=0")) {
            return Result(false, t("Root недоступен: ", "Root unavailable: ") + id.text.trim().take(120))
        }

        val label = su("getprop -Z $PROP")?.text?.trim().orEmpty()
        val parts = label.split(":")
        val propType = parts.getOrNull(2).orEmpty()
        if (!label.startsWith("u:object_r:") || !propType.contains("camera")) {
            return Result(false, t(
                "Не найдена камерная метка свойства (получено: $label). Устройство не поддерживается этой функцией.",
                "No camera property label found (got: $label). This device is not supported by this feature."
            ))
        }
        val domain = try { File("/proc/self/attr/current").readText().trim().trim('\u0000') } catch (_: Exception) { "" }
        val appType = domain.split(":").getOrNull(2).orEmpty().ifEmpty { "untrusted_app" }
        if (!Regex("[A-Za-z0-9_]+").matches(appType) || !Regex("[A-Za-z0-9_]+").matches(propType)) {
            return Result(false, t("Неожиданные имена типов SELinux.", "Unexpected SELinux type names."))
        }

        // 1) Allow this app domain to read the property file (live policy; lost on reboot).
        val rule = "allow $appType $propType file { read open getattr map }"
        val policy = su("magiskpolicy --live '$rule' 2>&1 || supolicy --live '$rule' 2>&1")
        if (policy == null || policy.code != 0) {
            return Result(false, t(
                "Не удалось изменить политику SELinux (нужен Magisk с magiskpolicy). ",
                "Could not change the SELinux policy (needs Magisk with magiskpolicy). "
            ) + policy?.text?.trim().orEmpty().take(120))
        }

        // 2) Append this package to the property value without removing other entries.
        val current = su("getprop $PROP")?.text?.trim().orEmpty()
        if (!Regex("[A-Za-z0-9._,-]*").matches(current)) {
            return Result(false, t("Неожиданное значение свойства: $current", "Unexpected property value: $current"))
        }
        val packages = current.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var droppedNote = ""
        if (context.packageName !in packages) {
            // Non-"ro." system properties cannot hold more than 91 characters (PROP_VALUE_MAX is 92 incl. NUL).
            // Put this package first, then keep the existing entries in order for as long as they fit.
            val maxLen = 91
            val kept = ArrayList<String>()
            val dropped = ArrayList<String>()
            kept.add(context.packageName)
            var len = context.packageName.length
            for (entry in packages) {
                if (len + 1 + entry.length <= maxLen) {
                    kept.add(entry)
                    len += 1 + entry.length
                } else {
                    dropped.add(entry)
                }
            }
            val value = kept.joinToString(",")
            if (dropped.isNotEmpty()) {
                droppedNote = t(
                    " Не поместились в свойство (вернутся после перезагрузки): " + dropped.joinToString(", ") + ".",
                    " Did not fit into the property (restored after a reboot): " + dropped.joinToString(", ") + "."
                )
            }
            val set = su("resetprop $PROP '$value' 2>&1 || setprop $PROP '$value' 2>&1")
            if (set == null || set.code != 0) {
                return Result(false, t("Не удалось записать свойство. ", "Could not write the property. ") +
                    set?.text?.trim().orEmpty().take(120))
            }
        }
        val after = su("getprop $PROP")?.text?.trim().orEmpty()
        return if (context.packageName in after.split(',')) {
            Result(true, t(
                "Готово (до перезагрузки телефона): $after.$droppedNote Приложение сейчас закроется, откройте его снова.",
                "Done (until the phone reboots): $after.$droppedNote The app will close now; open it again."
            ))
        } else {
            Result(false, t("Свойство не изменилось: $after", "The property did not change: $after"))
        }
    }
}
