package de.codinix.videoeditor

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Writes uncaught crashes to a file so they can be shown and copied on the next start.
 * Replaces the missing logcat for the tester.
 */
object CrashLog {
    private fun file(context: Context) = File(context.filesDir, "crash_last.txt")

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                // Neutral keys only; labels are localised when the report is shown (CrashReportText).
                val text = CrashReportText.build(
                    time = java.util.Date().toString(),
                    thread = thread.name,
                    version = BuildConfig.VERSION_NAME,
                    device = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}",
                    stackTrace = sw.toString(),
                )
                file(context).writeText(text)
            } catch (_: Exception) { }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Returns the last crash report and deletes it (a copy stays for the settings). */
    fun takeLast(context: Context): String? {
        val f = file(context)
        if (!f.exists()) return null
        val text = f.readText()
        File(context.filesDir, "crash_prev.txt").writeText(text)
        f.delete()
        return text
    }

    fun previous(context: Context): String? = File(context.filesDir, "crash_prev.txt").takeIf { it.exists() }?.readText()

    /** Short technical notes about handled failures (last 20 lines), shown with the crash report in the settings. */
    fun note(context: Context, line: String) {
        try {
            val f = File(context.filesDir, "notes.txt")
            val old = if (f.exists()) f.readLines() else emptyList()
            f.writeText((old + "${java.util.Date()} ${BuildConfig.VERSION_NAME} $line").takeLast(20).joinToString("\n"))
        } catch (_: Exception) { }
    }

    fun notes(context: Context): String? =
        File(context.filesDir, "notes.txt").takeIf { it.exists() }?.readText()?.ifBlank { null }

    /**
     * What Android itself recorded about our last process deaths (Android 11+): native crashes, freezes and
     * out-of-memory kills never reach the Java handler above. Technical text for the developer, not localised.
     */
    fun systemExits(context: Context): String? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        val names = mapOf(
            android.app.ApplicationExitInfo.REASON_CRASH to "CRASH",
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE to "CRASH_NATIVE",
            android.app.ApplicationExitInfo.REASON_ANR to "ANR",
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY to "LOW_MEMORY",
            android.app.ApplicationExitInfo.REASON_SIGNALED to "SIGNALED",
            android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "EXCESSIVE_RESOURCE_USAGE",
        )
        return try {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            am.getHistoricalProcessExitReasons(null, 0, 16).filter { it.reason in names }.take(6).joinToString("\n\n") { x ->
                val foreground = x.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                val head = "${java.util.Date(x.timestamp)}\n${names[x.reason]} status=${x.status} foreground=$foreground " +
                    "rss=${x.rss / 1024} MB\n${x.description ?: ""}"
                val trace = if (x.reason != android.app.ApplicationExitInfo.REASON_ANR) "" else
                    x.traceInputStream?.bufferedReader()?.use { it.readText() }?.let { t ->
                        val i = t.indexOf("\"main\""); if (i >= 0) "\n" + t.substring(i).take(2500) else ""
                    } ?: ""
                head + trace
            }.ifEmpty { null }
        } catch (_: Exception) { null }
    }

    /** Report with header labels in the app language; pass the activity context, not the application context. */
    fun localised(context: Context, report: String): String = CrashReportText.localise(report, mapOf(
        CrashReportText.TIME to context.getString(R.string.crash_label_time),
        CrashReportText.THREAD to context.getString(R.string.crash_label_thread),
        CrashReportText.VERSION to context.getString(R.string.crash_label_version),
        CrashReportText.DEVICE to context.getString(R.string.crash_label_device),
    ))
}
