package eu.kanade.tachiyomi.crash

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Calendar
import java.util.Date

/**
 * SY-specific file
 */
class CrashLogWriterTest {

    @Test
    fun `file name is clear and timestamped`() {
        val date = Calendar.getInstance().apply {
            set(2027, Calendar.JANUARY, 2, 9, 30, 5)
        }.time
        CrashLogWriter.fileName(date) shouldBe "tachirust-crash-2027-01-02-093005.txt"
    }

    @Test
    fun `content carries thread and stack trace`() {
        val content = CrashLogWriter.content(Date(0), "main", IllegalStateException("boom"))
        content shouldContain "TachiRust crash log"
        content shouldContain "Thread: main"
        content shouldContain "IllegalStateException: boom"
    }

    @Test
    fun `writes the log file into a writable folder`(@TempDir dir: File) {
        val file = CrashLogWriter.writeToDir(File(dir, "Download"), "tachirust-crash-x.txt", "log")
        file?.readText() shouldBe "log"
        file?.parentFile?.name shouldBe "Download"
    }

    @Test
    fun `unwritable location returns null instead of crashing`() {
        CrashLogWriter.writeToDir(null, "tachirust-crash-x.txt", "log") shouldBe null
        val blocker = File.createTempFile("blocker", null)
        try {
            // A regular file where a directory is needed: not writable as a folder.
            CrashLogWriter.writeToDir(File(blocker, "Download"), "x.txt", "log") shouldBe null
        } finally {
            blocker.delete()
        }
    }
}
