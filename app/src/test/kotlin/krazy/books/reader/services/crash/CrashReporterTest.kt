package krazy.books.reader.services.crash

import android.content.Context
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CrashReporterTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        CrashReporter.markHandled(context)
        clearCrashDirectories()
    }

    @After
    fun tearDown() {
        CrashReporter.markHandled(context)
        clearCrashDirectories()
    }

    @Test
    fun `crash filename contains timestamp and txt extension`() {
        val timestamp = fixedTime("2026-12-19 14:30:05")
        assertEquals(
            "crash-2026-12-19-14-30-05.txt",
            CrashReporter.crashLogFileName(timestamp)
        )
    }

    @Test
    fun `formatted crash report is flexmark markdown with metadata and fenced stack trace`() {
        val metadata = CrashMetadata(
            appVersionName = "1.2.3",
            appVersionCode = 42L,
            androidRelease = "16",
            sdkInt = 36,
            manufacturer = "TestMaker",
            model = "TestModel"
        )
        val markdown = CrashReporter.formatCrashMarkdown(
            timestampMs = fixedTime("2026-12-19 14:30:05"),
            fileName = "crash-2026-12-19-14-30-05.txt",
            threadName = "main",
            throwable = IllegalStateException("boom"),
            metadata = metadata
        )

        assertTrue(markdown.contains("# Krazy Reader Crash Report"))
        assertTrue(markdown.contains("crash-2026-12-19-14-30-05.txt"))
        assertTrue(markdown.contains("Krazy Reader 1.2.3 (42)"))
        assertTrue(markdown.contains("TestMaker TestModel"))
        assertTrue(markdown.contains("## Stack Trace"))
        assertTrue(markdown.contains("text\n"))
        assertTrue(markdown.contains("java.lang.IllegalStateException: boom"))
        assertTrue(markdown.contains("at "))
    }

    @Test
    fun `record crash dumps txt to crashes dir and pending report clears after handled`() {
        val key = fixedTime("2026-12-19 14:30:05")
        val file = CrashReporter.recordCrash(
            context = context,
            threadName = "main",
            throwable = IllegalArgumentException("bad input"),
            timestampMs = key
        )

        assertNotNull(file)
        file!!
        assertEquals("crash-2026-12-19-14-30-05.txt", file.name)
        assertEquals(".crashes", file.parentFile?.name)
        assertTrue(file.readText().contains("java.lang.IllegalArgumentException: bad input"))

        val pending = CrashReporter.loadPendingCrashLogs(context)
        assertNotNull(pending)
        assertTrue(pending!!.any { it.file.name == file.name })

        CrashReporter.markHandled(context)
        assertNull(CrashReporter.loadPendingCrashLogs(context))
    }

    @Test
    fun `pending report returns at most fifty most recent crash logs`() {
        val base = fixedTime("2030-01-01 00:00:00")
        val first = CrashReporter.recordCrash(
            context = context,
            threadName = "main",
            throwable = IllegalStateException("log 0"),
            timestampMs = base
        )
        assertNotNull(first)
        val dir = first!!.parentFile!!
        for (i in 1..54) {
            val name = CrashReporter.crashLogFileName(base + i * 1000L)
            File(dir, name).writeText("# crash $i\n")
        }
        val newest = CrashReporter.recordCrash(
            context = context,
            threadName = "main",
            throwable = IllegalStateException("newest"),
            timestampMs = base + 60_000L
        )
        assertNotNull(newest)

        val logs = CrashReporter.loadPendingCrashLogs(context)
        assertNotNull(logs)
        assertEquals(CrashReporter.MAX_RECENT_CRASH_LOGS, logs!!.size)
        assertEquals(newest!!.name, logs.first().fileName)
        assertFalse(logs.any { it.fileName == first.name })
    }

    private fun fixedTime(value: String): Long {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(value)!!.time
    }

    private fun clearCrashDirectories() {
        val dirs = mutableListOf<File>()
        runCatching {
            dirs.add(File(Environment.getExternalStorageDirectory(), "Krazy Reader/.crashes"))
        }
        context.getExternalFilesDir(null)?.let { dirs.add(File(it, ".crashes")) }
        dirs.add(File(context.filesDir, ".crashes"))
        dirs.forEach { dir ->
            runCatching {
                dir.listFiles()
                    ?.filter { it.name.startsWith(CrashReporter.CRASH_FILE_PREFIX) }
                    ?.forEach { it.delete() }
            }
        }
    }
}
