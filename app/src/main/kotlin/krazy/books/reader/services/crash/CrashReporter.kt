package krazy.books.reader.services.crash

import android.content.Context
import android.os.Build
import android.os.Environment
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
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

object CrashReporter {

    private const val PREFS_NAME = "krazy_crash_reports"
    private const val KEY_PENDING_PATH = "pending_crash_path"
    const val CRASH_FILE_PREFIX = "crash-"
    const val CRASH_FILE_EXTENSION = ".txt"
    const val MAX_RECENT_CRASH_LOGS = 50
    private const val CRASHES_DIR_NAME = ".crashes"
    private const val KRAZY_READER_DIR_NAME = "Krazy Reader"

    private val handlingCrash = AtomicBoolean(false)

    @Volatile
    private var installedPackageName: String? = null

    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(this) {
            if (installedPackageName == appContext.packageName) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            val handler = Thread.UncaughtExceptionHandler { thread, throwable ->
                if (handlingCrash.compareAndSet(false, true)) {
                    runCatching {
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
            Thread.setDefaultUncaughtExceptionHandler(handler)
            installedPackageName = appContext.packageName
        }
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

    fun recordCrash(
        context: Context,
        threadName: String,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): File? {
        val metadata = collectMetadata(context)
        val fileName = crashLogFileName(timestampMs)
        val markdown = formatCrashMarkdown(timestampMs, fileName, threadName, throwable, metadata)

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
        pendingPath?.let { path ->
            runCatching { File(path) }.getOrNull()?.let(::register)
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
        val candidates = mutableListOf<File>()
        runCatching { StorageVolumeEnumerator.defaultKrazyReaderFolder(context) }
            .getOrNull()
            ?.let { candidates.add(File(it, CRASHES_DIR_NAME)) }
        runCatching {
            File(Environment.getExternalStorageDirectory(), "$KRAZY_READER_DIR_NAME/$CRASHES_DIR_NAME")
        }.getOrNull()?.let { candidates.add(it) }
        context.getExternalFilesDir(null)?.let { candidates.add(File(it, CRASHES_DIR_NAME)) }
        candidates.add(File(context.filesDir, CRASHES_DIR_NAME))

        val seen = mutableSetOf<String>()
        return candidates.filter { dir ->
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            seen.add(key)
        }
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
