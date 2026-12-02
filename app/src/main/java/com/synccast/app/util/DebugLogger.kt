package com.synccast.app.util

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thread-safe ring-buffer logger that forwards logs to Android Logcat
 * and exposes the most recent lines to the Compose debug panels.
 */
object DebugLogger {
    private const val MAX_LOG_LINES = 100
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val lock = Any()
    private val buffer = ArrayDeque<String>(MAX_LOG_LINES)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun d(tag: String, message: String) {
        Log.d("SyncCast:$tag", message)
        append(tag, message)
    }

    fun i(tag: String, message: String) {
        Log.i("SyncCast:$tag", message)
        append(tag, message)
    }

    fun w(tag: String, message: String) {
        Log.w("SyncCast:$tag", message)
        append(tag, "WARN: $message")
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        Log.e("SyncCast:$tag", message, throwable)
        val suffix = throwable?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""
        append(tag, "ERR: $message$suffix")
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _logs.value = emptyList()
        }
    }

    private fun append(tag: String, message: String) {
        val timestamp = synchronized(timeFormat) { timeFormat.format(Date()) }
        val line = "$timestamp [$tag] $message"
        synchronized(lock) {
            if (buffer.size >= MAX_LOG_LINES) {
                buffer.removeFirst()
            }
            buffer.addLast(line)
            _logs.value = buffer.toList()
        }
    }
}
