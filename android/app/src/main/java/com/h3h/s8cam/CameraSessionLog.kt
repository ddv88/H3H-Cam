package com.h3h.s8cam

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

object CameraSessionLog {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun i(message: String) {
        Log.i("S8Cam", message)
        add("I", message)
    }

    fun w(message: String) {
        Log.w("S8Cam", message)
        add("W", message)
    }

    @Synchronized
    private fun add(level: String, message: String) {
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast(timeFormat.format(Date()) + " " + level + " " + message)
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}
