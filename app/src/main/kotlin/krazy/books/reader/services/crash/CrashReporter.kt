package krazy.books.reader.services.crash

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import krazy.books.crengine.CrengineLog
import krazy.books.crengine.CrengineLogLevel
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class CrashLog(
    val file: File,
    val markdown: String
) {
    val fileName: String get() = file.name
}

data class CrashMetadata(
    val appVersionName: String,
    val appVersionCode: Long,
    val androidRelease: String,
    val sdkInt: Int,
    val manufacturer: String,
    val model: String
)

enum class CrashLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

object CrashReporter {

    private const val PREFS_NAME = "krazy_crash_reports"
    private const val KEY_PENDING_PATH = "pending_crash_path"
    const val CRASH_FILE_PREFIX = "crash-"
    const val CRASH_FILE_EXTENSION = ".txt"
    const val READER_LOG_FILE_NAME = "reader.log"
    const val CRENGINE_LOG_FILE_NAME = "crengine.log"
    const val CRENGINE_JNI_LOG_FILE_NAME = "crengine-jni.log"
    const val PROCESS_EXIT_REPORT_PREFIX = "process-exit-"
    const val PROCESS_EXIT_TRACE_TEXT_SUFFIX = "-trace.txt"
    const val PROCESS_EXIT_TOMBSTONE_SUFFIX = "-tombstone.pb"
    const val MAX_RECENT_CRASH_LOGS = 50
    private const val CRASHES_DIR_NAME = ".crashes"
    private const val KRAZY_READER_DIR_NAME = "Krazy Reader"
    const val LOGCAT_TAG = "KrazyCrashReporter"
    private const val KEY_LAST_HANDLED_EXIT_TIMESTAMP = "last_handled_exit_timestamp"
    private const val MAX_HISTORICAL_EXIT_RECORDS = 10
    private const val MAX_PROCESS_STATE_SUMMARY_BYTES = 128
    private const val MAX_PROCESS_STATE_FIELD_CHARS = 30

    private val handledExitReasons: Set<Int> by lazy {
        setOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE
        )
    }

    private val handlingCrash = AtomicBoolean(false)
    private val logWriteLock = Any()
    @Volatile
    private var appContext: Context? = null
    private val activeActivities = Collections.synchronizedSet(
        Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
    )

    private val activityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            activeActivities.add(activity)
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            val changingConfigurations = activity.isChangingConfigurations
            activeActivities.remove(activity)
            if (!changingConfigurations && activeActivities.isEmpty()) {
                logExit(
                    context = activity.applicationContext,
                    reason = "Last activity destroyed: ${activity.javaClass.simpleName}"
                )
            }
        }
    }

    @Volatile
    private var installedPackageName: String? = null

    fun logExit(
        context: Context,
        reason: String,
        throwable: Throwable? = null
    ) {
        val packageName = runCatching { context.packageName }.getOrDefault("unknown")
        val message = "App exit ($packageName): $reason"
        runCatching {
            if (throwable != null) {
                Log.e(LOGCAT_TAG, message, throwable)
            } else {
                Log.e(LOGCAT_TAG, message)
            }
        }
        appendLog(READER_LOG_FILE_NAME, CrashLogLevel.ERROR, LOGCAT_TAG, message, throwable)
    }

    fun logReader(
        level: CrashLogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null
    ) {
        logcat(level, tag, message, throwable)
        appendLog(READER_LOG_FILE_NAME, level, tag, message, throwable)
    }

    fun logCrengine(
        level: CrashLogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null
    ) {
        logcat(level, tag, message, throwable)
        appendLog(CRENGINE_LOG_FILE_NAME, level, tag, message, throwable)
    }

    fun publicCrashDirectory(context: Context): File? {
        val readerFolder = runCatching {
            StorageVolumeEnumerator.defaultKrazyReaderFolder(context)
        }.getOrNull() ?: runCatching {
            File(Environment.getExternalStorageDirectory(), KRAZY_READER_DIR_NAME)
        }.getOrNull()
        return readerFolder?.let { File(it, CRASHES_DIR_NAME) }
    }

    private fun logcat(
        level: CrashLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?
    ) {
        runCatching {
            when (level) {
                CrashLogLevel.DEBUG -> if (throwable != null) Log.d(tag, message, throwable) else Log.d(tag, message)
                CrashLogLevel.INFO -> if (throwable != null) Log.i(tag, message, throwable) else Log.i(tag, message)
                CrashLogLevel.WARN -> if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
                CrashLogLevel.ERROR -> if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
            }
        }
    }

    private fun appendLog(
        fileName: String,
        level: CrashLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?
    ) {
        val context = appContext ?: return
        val directory = publicCrashDirectory(context) ?: return
        synchronized(logWriteLock) {
            runCatching {
                if (!directory.isDirectory && !directory.mkdirs()) return
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                val entry = buildString {
                    append(timestamp)
                    append(" [")
                    append(level.name)
                    append("] [")
                    append(tag)
                    append("] ")
                    append(message)
                    if (throwable != null) {
                        append('\n')
                        append(throwable.stackTraceToString().trimEnd())
                    }
                    append('\n')
                }
                File(directory, fileName).appendText(entry, Charsets.UTF_8)
            }
        }
    }

    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(this) {
            CrashReporter.appContext = appContext
            if (installedPackageName == appContext.packageName) return
            val crashDir = publicCrashDirectory(appContext)
            if (crashDir == null) {
                runCatching {
                    Log.e(LOGCAT_TAG, "Public crash directory unavailable: no external storage root")
                }
            } else if (!crashDir.isDirectory && !crashDir.mkdirs()) {
                runCatching {
                    Log.e(LOGCAT_TAG, "Unable to create public crash directory: ${crashDir.absolutePath}")
                }
            }
            CrengineLog.install(
                sink = { level, tag, message, throwable ->
                    logCrengine(level.toCrashLogLevel(), tag, message, throwable)
                },
                nativeLogFile = crashDir?.let {
                    File(it, CRENGINE_JNI_LOG_FILE_NAME).absolutePath
                }
            )
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            val handler = Thread.UncaughtExceptionHandler { thread, throwable ->
                if (handlingCrash.compareAndSet(false, true)) {
                    runCatching {
                        logExit(appContext, "Uncaught exception on thread ${thread.name}", throwable)
                        recordCrash(appContext, thread.name, throwable)
                    }
                }
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                }
            }
            if (appContext is Application) {
                appContext.registerActivityLifecycleCallbacks(activityLifecycleCallbacks)
            }
            Thread.setDefaultUncaughtExceptionHandler(handler)
            installedPackageName = appContext.packageName
            logReader(
                CrashLogLevel.INFO,
                LOGCAT_TAG,
                "CrashReporter installed; public crash directory=${crashDir?.absolutePath ?: "unavailable"}"
            )
        }
    }

    private fun CrengineLogLevel.toCrashLogLevel(): CrashLogLevel = when (this) {
        CrengineLogLevel.DEBUG -> CrashLogLevel.DEBUG
        CrengineLogLevel.INFO -> CrashLogLevel.INFO
        CrengineLogLevel.WARN -> CrashLogLevel.WARN
        CrengineLogLevel.ERROR -> CrashLogLevel.ERROR
    }

    fun setProcessStateSummary(
        context: Context,
        screen: String,
        bookFormat: String? = null,
        openStage: String? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val appContext = context.applicationContext ?: context
            val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching
            manager.setProcessStateSummary(
                buildProcessStateSummary(screen, bookFormat, openStage)
            )
        }.onFailure { failure ->
            runCatching { Log.w(LOGCAT_TAG, "Failed to set process state summary", failure) }
        }
    }

    internal fun buildProcessStateSummary(
        screen: String,
        bookFormat: String?,
        openStage: String?
    ): ByteArray {
        val summary = "screen=${sanitizeProcessStateValue(screen)}|" +
            "format=${sanitizeProcessStateValue(bookFormat ?: "none")}|" +
            "stage=${sanitizeProcessStateValue(openStage ?: "unknown")}"
        val bytes = summary.toByteArray(Charsets.UTF_8)
        return if (bytes.size < MAX_PROCESS_STATE_SUMMARY_BYTES) {
            bytes
        } else {
            bytes.copyOf(MAX_PROCESS_STATE_SUMMARY_BYTES - 1)
        }
    }

    private fun sanitizeProcessStateValue(value: String): String {
        return value.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(MAX_PROCESS_STATE_FIELD_CHARS)
            .ifBlank { "unknown" }
    }

    fun captureHistoricalProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val appContext = context.applicationContext ?: context
            val directory = publicCrashDirectory(appContext) ?: return@runCatching
            val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching
            val history = runCatching {
                manager.getHistoricalProcessExitReasons(
                    appContext.packageName,
                    0,
                    MAX_HISTORICAL_EXIT_RECORDS
                )
            }.getOrNull().orEmpty()
            if (history.isEmpty()) return@runCatching

            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastHandled = prefs.getLong(KEY_LAST_HANDLED_EXIT_TIMESTAMP, 0L)
            val newExits = history
                .filter { it.reason in handledExitReasons && it.timestamp > lastHandled }
                .sortedBy { it.timestamp }
            if (newExits.isEmpty()) return@runCatching

            if (!directory.isDirectory && !directory.mkdirs()) {
                runCatching {
                    Log.e(LOGCAT_TAG, "Unable to create public crash directory: ${directory.absolutePath}")
                }
                return@runCatching
            }

            var handledTimestamp = lastHandled
            for (exit in newExits) {
                val report = runCatching {
                    writeProcessExitReport(appContext, directory, exit)
                }.getOrNull() ?: break
                handledTimestamp = maxOf(handledTimestamp, exit.timestamp)
                prefs.edit()
                    .putLong(KEY_LAST_HANDLED_EXIT_TIMESTAMP, handledTimestamp)
                    .commit()
                val reasonName = processExitReasonName(exit.reason)
                val traceName = report.traceFile?.name
                logReader(
                    if (isCrashLikeReason(exit.reason)) CrashLogLevel.ERROR else CrashLogLevel.WARN,
                    LOGCAT_TAG,
                    "Historical process exit: time=${formatTimestamp(exit.timestamp)} " +
                        "reason=$reasonName(${exit.reason}) status=${formatExitStatus(exit.status)} " +
                        "process=${safeField(exit.processName)} pid=${exit.pid} " +
                        "importance=${exit.importance} pss=${exit.pss}kB rss=${exit.rss}kB " +
                        "summary=${formatProcessStateSummary(exit.processStateSummary)} " +
                        "report=${report.file.name} trace=${traceName ?: "none"}"
                )
            }
        }.onFailure { failure ->
            runCatching { Log.e(LOGCAT_TAG, "Failed to read historical process exits", failure) }
        }
    }

    private data class ProcessExitReport(
        val file: File,
        val traceFile: File?
    )

    private fun writeProcessExitReport(
        context: Context,
        directory: File,
        exit: ApplicationExitInfo
    ): ProcessExitReport? {
        val timestamp = exit.timestamp
        val baseName = uniqueProcessExitBaseName(directory, timestamp, exit.pid)
        val reportFile = File(directory, "$baseName.txt")
        val traceFile = saveProcessExitTrace(directory, baseName, exit)
        val metadata = collectMetadata(context)
        val report = buildString {
            appendLine("# Krazy Reader Process Exit Report")
            appendLine()
            appendLine("- **Time:** `${formatTimestamp(timestamp)}` ($timestamp)")
            appendLine(
                "- **App:** `Krazy Reader ${metadata.appVersionName} " +
                    "(${metadata.appVersionCode})`"
            )
            appendLine("- **Android:** `${metadata.androidRelease} (API ${metadata.sdkInt})`")
            appendLine("- **Device:** `${metadata.manufacturer} ${metadata.model}`")
            appendLine(
                "- **Process:** `${safeField(exit.processName)} (pid ${exit.pid})`"
            )
            appendLine(
                "- **Reason:** `${processExitReasonName(exit.reason)} (${exit.reason})`"
            )
            appendLine("- **Status:** `${formatExitStatus(exit.status)}`")
            appendLine("- **Description:** `${safeField(exit.description)}`")
            appendLine("- **Importance:** `${exit.importance}`")
            appendLine("- **PSS:** `${exit.pss} kB`")
            appendLine("- **RSS:** `${exit.rss} kB`")
            appendLine(
                "- **Process State Summary:** " +
                    "`${formatProcessStateSummary(exit.processStateSummary)}`"
            )
            appendLine(
                "- **Trace:** ${traceFile?.let { "`${it.name}`" } ?: "(unavailable)"}"
            )
        }
        return runCatching {
            reportFile.writeText(report, Charsets.UTF_8)
            if (reportFile.isFile && reportFile.length() > 0L) {
                ProcessExitReport(reportFile, traceFile)
            } else {
                reportFile.delete()
                traceFile?.delete()
                null
            }
        }.getOrElse {
            reportFile.delete()
            traceFile?.delete()
            null
        }
    }

    private fun saveProcessExitTrace(
        directory: File,
        baseName: String,
        exit: ApplicationExitInfo
    ): File? {
        val traceFile = when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
                File(directory, "$baseName$PROCESS_EXIT_TRACE_TEXT_SUFFIX")
            }
            ApplicationExitInfo.REASON_CRASH_NATIVE -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
                File(directory, "$baseName$PROCESS_EXIT_TOMBSTONE_SUFFIX")
            }
            else -> return null
        }
        val input = runCatching { exit.traceInputStream }.getOrNull() ?: return null
        return runCatching {
            input.use { source ->
                traceFile.outputStream().use { target ->
                    source.copyTo(target, 64 * 1024)
                }
            }
            if (traceFile.isFile && traceFile.length() > 0L) {
                traceFile
            } else {
                traceFile.delete()
                null
            }
        }.getOrElse {
            traceFile.delete()
            null
        }
    }

    private fun uniqueProcessExitBaseName(
        directory: File,
        timestampMs: Long,
        pid: Int
    ): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US)
            .format(Date(timestampMs))
        val base = "$PROCESS_EXIT_REPORT_PREFIX$stamp-$pid"
        if (!File(directory, "$base.txt").exists()) return base
        var suffix = 2
        while (File(directory, "$base-$suffix.txt").exists()) suffix++
        return "$base-$suffix"
    }

    private fun formatTimestamp(timestampMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .format(Date(timestampMs))
    }

    private fun formatExitStatus(status: Int): String {
        val signal = signalName(status)
        return if (signal != null) "$status ($signal)" else status.toString()
    }

    private fun signalName(signal: Int): String? = when (signal) {
        4 -> "SIGILL"
        5 -> "SIGTRAP"
        6 -> "SIGABRT"
        7 -> "SIGBUS"
        8 -> "SIGFPE"
        9 -> "SIGKILL"
        11 -> "SIGSEGV"
        13 -> "SIGPIPE"
        14 -> "SIGALRM"
        15 -> "SIGTERM"
        else -> null
    }

    private fun processExitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "REASON_UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "REASON_EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "REASON_ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "REASON_INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "REASON_PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "REASON_EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "REASON_USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "REASON_USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "REASON_DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "REASON_OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "REASON_FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "REASON_PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "REASON_PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    private fun isCrashLikeReason(reason: Int): Boolean {
        return reason == ApplicationExitInfo.REASON_CRASH ||
            reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
            reason == ApplicationExitInfo.REASON_ANR
    }

    private fun formatProcessStateSummary(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return "(none)"
        val decoded = String(bytes, Charsets.UTF_8)
            .replace('\u0000', ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
        return decoded.ifEmpty { "(empty)" }.take(512)
    }

    private fun safeField(value: String?): String {
        return value.orEmpty()
            .replace('`', '\'')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
    }

    fun crashLogFileName(timestampMs: Long): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).format(Date(timestampMs))
        return "$CRASH_FILE_PREFIX$stamp$CRASH_FILE_EXTENSION"
    }

    fun formatCrashMarkdown(
        timestampMs: Long,
        fileName: String,
        threadName: String,
        throwable: Throwable,
        metadata: CrashMetadata
    ): String {
        val readableTimestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
        val stackTrace = throwable.stackTraceToString().trimEnd()
        val fence = codeFenceFor(stackTrace)
        val safeThread = threadName.replace('`', '\'')
        val summary = throwable.toString()
            .lineSequence()
            .firstOrNull()
            .orEmpty()
            .replace('`', '\'')
            .take(240)

        return buildString {
            appendLine("# Krazy Reader Crash Report")
            appendLine()
            appendLine("- **File:** `$fileName`")
            appendLine("- **Timestamp:** `$readableTimestamp`")
            appendLine("- **App:** `Krazy Reader ${metadata.appVersionName} (${metadata.appVersionCode})`")
            appendLine("- **Android:** `${metadata.androidRelease} (API ${metadata.sdkInt})`")
            appendLine("- **Device:** `${metadata.manufacturer} ${metadata.model}`")
            appendLine("- **Thread:** `$safeThread`")
            if (summary.isNotBlank()) {
                appendLine("- **Exception:** `$summary`")
            }
            appendLine()
            appendLine("## Stack Trace")
            appendLine()
            appendLine("${fence}text")
            appendLine(stackTrace)
            appendLine(fence)
        }
    }

    fun createCrashLog(
        context: Context,
        threadName: String,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): CrashLog {
        val metadata = collectMetadata(context)
        val fileName = crashLogFileName(timestampMs)
        val markdown = formatCrashMarkdown(timestampMs, fileName, threadName, throwable, metadata)
        return CrashLog(File(fileName), markdown)
    }

    fun recordCrash(
        context: Context,
        threadName: String,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): File? {
        val crashLog = createCrashLog(context, threadName, throwable, timestampMs)
        val markdown = crashLog.markdown

        for (dir in crashDirectories(context)) {
            val file = runCatching {
                if (!dir.isDirectory && !dir.mkdirs()) return@runCatching null
                val target = uniqueCrashFile(dir, timestampMs)
                target.writeText(markdown, Charsets.UTF_8)
                if (target.isFile && target.length() > 0L) target else null
            }.getOrNull()
            if (file != null) {
                runCatching {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_PENDING_PATH, file.absolutePath)
                        .commit()
                }
                return file
            }
        }
        return null
    }

    fun loadPendingCrashLogs(
        context: Context,
        limit: Int = MAX_RECENT_CRASH_LOGS
    ): List<CrashLog>? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_PENDING_PATH)) return null
        val logs = loadRecentCrashLogs(context, limit)
        if (logs.isEmpty()) {
            markHandled(context)
            return null
        }
        return logs
    }

    fun markHandled(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PENDING_PATH)
                .apply()
        }
    }

    private fun loadRecentCrashLogs(
        context: Context,
        limit: Int
    ): List<CrashLog> {
        val pendingPath = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_PATH, null)
        val files = LinkedHashMap<String, File>()

        fun register(file: File) {
            if (!file.isFile) return
            if (!file.name.startsWith(CRASH_FILE_PREFIX) || !file.name.endsWith(CRASH_FILE_EXTENSION)) return
            val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            files.putIfAbsent(key, file)
        }

        crashDirectories(context).forEach { dir ->
            runCatching { dir.listFiles() }.getOrNull()?.forEach(::register)
        }
        val publicDirectoryKeys = crashDirectories(context).map { dir ->
            runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        }.toSet()
        pendingPath?.let { path ->
            val pendingFile = runCatching { File(path) }.getOrNull() ?: return@let
            val parentKey = pendingFile.parentFile?.let { parent ->
                runCatching { parent.canonicalPath }.getOrDefault(parent.absolutePath)
            }
            if (parentKey in publicDirectoryKeys) register(pendingFile)
        }

        return files.values
            .sortedWith(
                compareByDescending<File> { crashTimestampSortKey(it.name) }
                    .thenByDescending { it.name }
                    .thenByDescending { it.lastModified() }
            )
            .take(limit.coerceAtLeast(1))
            .mapNotNull { file ->
                runCatching { CrashLog(file, file.readText(Charsets.UTF_8)) }.getOrNull()
            }
    }

    private fun crashTimestampSortKey(fileName: String): String {
        return Regex("^crash-(\\d{4}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{2})")
            .find(fileName)
            ?.groupValues
            ?.getOrNull(1)
            .orEmpty()
    }

    private fun uniqueCrashFile(dir: File, timestampMs: Long): File {
        val baseName = crashLogFileName(timestampMs)
        val first = File(dir, baseName)
        if (!first.exists()) return first
        val stem = baseName.removeSuffix(CRASH_FILE_EXTENSION)
        var suffix = 2
        while (true) {
            val candidate = File(dir, "$stem-$suffix$CRASH_FILE_EXTENSION")
            if (!candidate.exists()) return candidate
            suffix++
        }
    }

    private fun crashDirectories(context: Context): List<File> {
        val directory = publicCrashDirectory(context) ?: return emptyList()
        return listOf(directory)
    }

    private fun collectMetadata(context: Context): CrashMetadata {
        val packageInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val versionName = packageInfo?.versionName ?: "unknown"
        val versionCode = if (packageInfo != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
        } else {
            0L
        }
        return CrashMetadata(
            appVersionName = versionName,
            appVersionCode = versionCode,
            androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { "unknown" },
            sdkInt = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "unknown" },
            model = Build.MODEL.orEmpty().ifBlank { "unknown" }
        )
    }

    private fun codeFenceFor(content: String): String {
        val maxTildes = Regex("~+").findAll(content).maxOfOrNull { it.value.length } ?: 0
        return "~".repeat(maxOf(3, maxTildes + 1))
    }
}
