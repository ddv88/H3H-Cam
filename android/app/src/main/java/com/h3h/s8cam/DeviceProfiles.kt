package com.h3h.s8cam

import android.content.Context
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

object DeviceProfiles {
    const val FLAG_PROPERTY = "debug.h3h.exp"

    data class ExtraStream(
        val format: Int,                      // android.graphics.ImageFormat value: PRIVATE=34, YUV_420_888=35, JPEG=256
        val width: Int,
        val height: Int,
        val maxImages: Int,
        val gpuSampled: Boolean = false,      // HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE (API 29+)
        val repeatingTarget: Boolean = false
    )

    data class Recipe(
        val id: String,
        val manufacturer: String?,
        val models: List<String>,
        val minSdk: Int,
        val maxSdk: Int,
        val operationMode: Int,
        val extraStreams: List<ExtraStream>,
        val minFps: Int,
        val cameraIds: List<String>,
        val note: String
    )

    private val builtIn = listOf(
        Recipe(
            id = "asus-zenfone7-vendor-opmode-60fps",
            manufacturer = "asus",
            models = listOf("ASUS_I002D"),
            minSdk = 30,
            maxSdk = 99,
            operationMode = 360962,
            extraStreams = listOf(
                ExtraStream(format = 34, width = 1920, height = 1080, maxImages = 4, gpuSampled = true, repeatingTarget = true),
                ExtraStream(format = 256, width = 3840, height = 2160, maxImages = 1)
            ),
            minFps = 60,
            cameraIds = emptyList(),
            note = "Stock com.asus.camera 1080p60: operation mode 360962 (0x58202) + 3 streams. Verified on camera 6, 1080p: " +
                "HAL 'Video With Liveshot, ZSL', sensor usecase 7, 60.0 FPS. With 3 streams but operation mode 0 the HAL " +
                "chooses sensor usecase 9 (30 FPS). 4K is not verified."
        )
    )

    @Volatile private var appContext: Context? = null
    @Volatile private var cache: Pair<Long, Recipe?>? = null

    fun attach(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    private fun flagTokens(): List<String> {
        val value = try {
            Runtime.getRuntime().exec(arrayOf("getprop", FLAG_PROPERTY)).inputStream.bufferedReader().use { it.readText().trim() }
        } catch (_: Exception) {
            ""
        }
        return value.split(',').map { it.trim() }
    }

    fun active(): Recipe? {
        val ctx = appContext ?: return null
        val now = SystemClock.elapsedRealtime()
        cache?.let { if (now - it.first < 5000) return it.second }
        val recipe = if ("off" in flagTokens()) null else loadAll(ctx).firstOrNull { matches(it) }
        cache = now to recipe
        return recipe
    }

    fun recipeFor(cameraId: String, fps: Int): Recipe? =
        active()?.takeIf { fps >= it.minFps && (it.cameraIds.isEmpty() || cameraId in it.cameraIds) }

    fun loadAll(context: Context): List<Recipe> = parseExternal(context) + builtIn

    private fun matches(r: Recipe): Boolean {
        if (Build.VERSION.SDK_INT !in r.minSdk..r.maxSdk) return false
        val manufacturer = r.manufacturer
        if (manufacturer != null && !manufacturer.equals(Build.MANUFACTURER, ignoreCase = true)) return false
        if (r.models.isNotEmpty() && r.models.none {
                it.equals(Build.MODEL, ignoreCase = true) || it.equals(Build.DEVICE, ignoreCase = true)
            }) return false
        return true
    }

    private fun parseExternal(context: Context): List<Recipe> {
        val file = File(context.getExternalFilesDir(null), "h3h/profiles.json")
        if (!file.isFile) return emptyList()
        return try {
            val array = JSONObject(file.readText(Charsets.UTF_8)).getJSONArray("profiles")
            (0 until array.length()).mapNotNull { parseRecipe(array.getJSONObject(it)) }
        } catch (e: Throwable) {
            CameraSessionLog.w("profiles.json ignored: ${e.message}")
            emptyList()
        }
    }

    private fun parseRecipe(o: JSONObject): Recipe? = try {
        fun strings(name: String): List<String> {
            val a = o.optJSONArray(name) ?: return emptyList()
            return (0 until a.length()).map { a.getString(it) }
        }
        val streams = o.optJSONArray("extraStreams")?.let { a ->
            (0 until a.length()).map { i ->
                val s = a.getJSONObject(i)
                ExtraStream(
                    format = s.getInt("format"),
                    width = s.getInt("width"),
                    height = s.getInt("height"),
                    maxImages = s.optInt("maxImages", 2),
                    gpuSampled = s.optBoolean("gpuSampled", false),
                    repeatingTarget = s.optBoolean("repeatingTarget", false)
                )
            }
        } ?: emptyList()
        Recipe(
            id = o.getString("id"),
            manufacturer = if (o.isNull("manufacturer")) null else o.optString("manufacturer").ifEmpty { null },
            models = strings("models"),
            minSdk = o.optInt("minSdk", 0),
            maxSdk = o.optInt("maxSdk", 99),
            operationMode = o.optInt("operationMode", 0),
            extraStreams = streams,
            minFps = o.optInt("minFps", 60),
            cameraIds = strings("cameraIds"),
            note = o.optString("note", "")
        )
    } catch (e: Throwable) {
        CameraSessionLog.w("profile skipped: ${e.message}")
        null
    }
}
