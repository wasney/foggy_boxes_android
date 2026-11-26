package com.wasney.foggyboxes.settings

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogger {

    private const val CRASH_FILE_NAME = "last_crash.txt"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeCrash(appContext, thread.name, throwable)
            } catch (_: Throwable) {
                // Avoid recursive crash loops
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrash(context: Context, threadName: String, throwable: Throwable) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val report = buildString {
            appendLine("=== Foggy Boxes Crash Report ===")
            appendLine("Time: $timestamp")
            appendLine("Thread: $threadName")
            appendLine()
            append(sw.toString())
        }
        File(context.filesDir, CRASH_FILE_NAME).writeText(report)
    }

    fun readLastCrash(context: Context): String {
        val file = File(context.filesDir, CRASH_FILE_NAME)
        return if (file.exists()) {
            file.readText()
        } else {
            "No crashes recorded."
        }
    }

    fun clearLastCrash(context: Context) {
        val file = File(context.filesDir, CRASH_FILE_NAME)
        if (file.exists()) {
            file.delete()
        }
    }
}
