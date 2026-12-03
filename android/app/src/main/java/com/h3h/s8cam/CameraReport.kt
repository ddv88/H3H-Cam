package com.h3h.s8cam

import android.content.ContentValues
import android.content.Context
import android.hardware.Camera
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecList
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CameraReport {
    private const val MAX_VALUE_CHARS = 600
    private const val MAX_PROPERTY_LINES = 300

    fun collect(context: Context): String {
        val sb = StringBuilder()
        fun line(text: String = "") { sb.append(text).append("\n") }

        line("H3H CAM camera report")
        line("created: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            line("app: ${context.packageName} ${info.versionName}")
        } catch (_: Throwable) {
        }
        line()
        line("== Device")
        line("manufacturer=${Build.MANUFACTURER} brand=${Build.BRAND} model=${Build.MODEL} device=${Build.DEVICE}")
        line("product=${Build.PRODUCT} hardware=${Build.HARDWARE} board=${Build.BOARD}")
        line("sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} patch=${Build.VERSION.SECURITY_PATCH}")
        line("fingerprint=${Build.FINGERPRINT}")
        line()
        line("== Profile")
        val recipe = DeviceProfiles.active()
        line("active recipe: " + (recipe?.id ?: "none"))
        if (recipe != null) line("recipe: $recipe")
        line("known recipes: " + DeviceProfiles.loadAll(context).joinToString { it.id })
        line()

        line("== System properties readable by the app (camera related)")
        try {
            val out = Runtime.getRuntime().exec(arrayOf("getprop")).inputStream.bufferedReader().use { it.readText() }
            val matching = out.split("\n").filter { it.contains("camera", ignoreCase = true) || it.contains("cam.", ignoreCase = true) }
            matching.take(MAX_PROPERTY_LINES).forEach { line(it) }
            if (matching.isEmpty()) line("(none readable)")
        } catch (e: Throwable) {
            line("getprop failed: ${e.javaClass.simpleName} ${e.message}")
        }
        line()

        val manager = context.getSystemService(CameraManager::class.java)
        val ids = try {
            manager.cameraIdList.toList()
        } catch (e: Throwable) {
            line("cameraIdList ERROR ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
        line("== Camera2 ids visible to the app: $ids")
        for (id in ids) {
            line()
            line("--- Camera2 id=$id")
            try {
                describeCamera2(manager.getCameraCharacteristics(id)) { text -> line(text) }
            } catch (e: Throwable) {
                line("characteristics ERROR ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        line()

        line("== Camera1")
        if (StreamStats.running) {
            line("skipped: a stream is running")
        } else {
            try {
                val count = Camera.getNumberOfCameras()
                line("count=$count")
                for (i in 0 until count) {
                    var camera: Camera? = null
                    try {
                        camera = Camera.open(i)
                        val params = camera.parameters.flatten().split(';')
                        line("--- Camera1 id=$i")
                        params.filter {
                            it.contains("fps") || it.contains("hfr") || it.contains("hsr") ||
                                it.startsWith("video-size") || it.startsWith("preview-size")
                        }.forEach { line("  $it") }
                    } catch (e: Throwable) {
                        line("--- Camera1 id=$i ERROR ${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        try { camera?.release() } catch (_: Throwable) {}
                    }
                }
            } catch (e: Throwable) {
                line("ERROR ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        line()

        line("== Video encoders (avc, hevc)")
        try {
            for (info in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
                if (!info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type != "video/avc" && type != "video/hevc") continue
                    val caps = try { info.getCapabilitiesForType(type).videoCapabilities } catch (_: Throwable) { null } ?: continue
                    val hw = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated.toString() else "?"
                    val fps1080 = try { caps.getSupportedFrameRatesFor(1920, 1080).toString() } catch (_: Throwable) { "n/a" }
                    val fps4k = try { caps.getSupportedFrameRatesFor(3840, 2160).toString() } catch (_: Throwable) { "n/a" }
                    line("${info.name} [$type] hw=$hw 1080p fps=$fps1080 | 4K fps=$fps4k | bitrate=${caps.bitrateRange}")
                }
            }
        } catch (e: Throwable) {
            line("ERROR ${e.javaClass.simpleName}: ${e.message}")
        }
        line()

        line("== Session log (newest last)")
        val log = CameraSessionLog.snapshot()
        if (log.isEmpty()) line("(empty: start a stream first, then create the report)") else log.forEach { line(it) }
        return sb.toString()
    }

    @Suppress("UNCHECKED_CAST")
    private fun describeCamera2(c: CameraCharacteristics, line: (String) -> Unit) {
        line("facing=${c.get(CameraCharacteristics.LENS_FACING)} hardwareLevel=${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
        line("activeArray=${c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)}")
        line("focalLengths=${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()}")
        line("capabilities=${c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.joinToString()}")
        line("physicalIds=" + try { c.physicalCameraIds.sorted() } catch (_: Throwable) { "-" })
        line("aeFpsRanges=" + (c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.joinToString() ?: "null"))
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            for ((label, format) in listOf("PRIVATE" to 34, "YUV_420_888" to 35, "JPEG" to 256)) {
                val sizes = try { map.getOutputSizes(format)?.toList().orEmpty() } catch (_: Throwable) { emptyList<Size>() }
                line("outputSizes[$label] (${sizes.size}): " + sizes.take(40).joinToString(" ") { "${it.width}x${it.height}" })
            }
            for (size in listOf(Size(1920, 1080), Size(3840, 2160))) {
                for ((label, format) in listOf("PRIVATE" to 34, "YUV_420_888" to 35)) {
                    val d = try { map.getOutputMinFrameDuration(format, size) } catch (_: Throwable) { -1L }
                    val fps = if (d > 0) String.format(Locale.US, "%.1f fps", 1e9 / d) else "n/a"
                    line("minFrameDuration[$label ${size.width}x${size.height}] = $d ns ($fps)")
                }
            }
            try {
                val hs = map.highSpeedVideoSizes
                line("highSpeedSizes (${hs.size}): " + hs.joinToString(" ") { s ->
                    "${s.width}x${s.height}" + map.getHighSpeedVideoFpsRangesFor(s).joinToString(",", "{", "}")
                })
            } catch (_: Throwable) {
                line("highSpeedSizes: n/a")
            }
        }
        try {
            line("availableSessionKeys=" + c.availableSessionKeys.joinToString { it.name })
        } catch (_: Throwable) {
        }
        try {
            val vendorRequest = c.availableCaptureRequestKeys.map { it.name }.filter { !it.startsWith("android.") }
            line("vendorRequestKeys (${vendorRequest.size}): " + vendorRequest.joinToString())
        } catch (_: Throwable) {
        }
        line("all characteristics keys:")
        for (key in c.keys) {
            val value = try { c.get(key as CameraCharacteristics.Key<Any>) } catch (e: Throwable) { "ERROR ${e.javaClass.simpleName}" }
            line("  ${key.name} = ${valueText(value)}")
        }
    }

    private fun valueText(v: Any?): String {
        val s = when (v) {
            null -> "null"
            is IntArray -> v.joinToString(",", "[", "]")
            is LongArray -> v.joinToString(",", "[", "]")
            is FloatArray -> v.joinToString(",", "[", "]")
            is DoubleArray -> v.joinToString(",", "[", "]")
            is ByteArray -> v.joinToString(",", "[", "]")
            is BooleanArray -> v.joinToString(",", "[", "]")
            is Array<*> -> java.util.Arrays.deepToString(v)
            else -> v.toString()
        }
        return if (s.length > MAX_VALUE_CHARS) s.substring(0, MAX_VALUE_CHARS) + "...(" + s.length + " chars)" else s
    }

    fun save(context: Context): String {
        val text = collect(context)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "h3h-camera-report-${Build.MODEL}-$stamp.txt".replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/H3H-CAM")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            return "Download/H3H-CAM/$name"
        }
        val dir = File(context.getExternalFilesDir(null), "reports").apply { mkdirs() }
        val file = File(dir, name)
        file.writeText(text, Charsets.UTF_8)
        return file.absolutePath
    }
}
