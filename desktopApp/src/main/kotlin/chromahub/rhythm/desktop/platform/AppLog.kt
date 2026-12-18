// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.platform

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Everything the app prints (stdout, stderr, crashes) also goes to %LOCALAPPDATA%\Rhythm\logs\rhythm.log, with a time
 * on each line. The log from the run before is kept as rhythm.1.log; a log over 8 MB starts again.
 * No passwords or tokens are printed anywhere in the app.
 */
object AppLog {
    private const val MAX = 8L * 1024 * 1024

    fun start() {
        runCatching {
            val dir = File(System.getenv("LOCALAPPDATA") ?: return, "Rhythm\\logs").apply { mkdirs() }
            val log = File(dir, "rhythm.log")
            if (log.isFile) log.copyTo(File(dir, "rhythm.1.log"), overwrite = true)
            val file = Lines(FileOutputStream(log, false))
            System.setOut(PrintStream(Tee(System.out, file), true, Charsets.UTF_8))
            System.setErr(PrintStream(Tee(System.err, file), true, Charsets.UTF_8))
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                System.err.println("E/Rhythm: uncaught in ${t.name}")
                e.printStackTrace()
            }
            println("I/Rhythm: started ${LocalDateTime.now()} | Java ${System.getProperty("java.version")} | ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
        }
    }

    /** Writes whole lines with the time in front; Subsonic sign-in values in URLs (t, s, p) are blanked; stops past MAX. */
    private class Lines(private val out: OutputStream) : OutputStream() {
        private val line = java.io.ByteArrayOutputStream()
        private var written = 0L
        private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS ")
        @Synchronized override fun write(b: Int) {
            line.write(b)
            if (b == '\n'.code || line.size() > 16_384) flushLine()
        }
        @Synchronized override fun flush() { if (line.size() > 0) flushLine() }
        private fun flushLine() {
            if (written <= MAX) {
                val text = LocalDateTime.now().format(fmt) + redact(line.toString(Charsets.UTF_8))
                val bytes = text.toByteArray(Charsets.UTF_8)
                out.write(bytes); out.flush()
                written += bytes.size
            }
            line.reset()
        }
    }

    private val secret = Regex("([?&](?:t|s|p|token|password)=)[^&\\s\"']*", RegexOption.IGNORE_CASE)
    fun redact(s: String): String = secret.replace(s, "$1***")

    private class Tee(private val a: OutputStream, private val b: OutputStream) : OutputStream() {
        override fun write(x: Int) { runCatching { a.write(x) }; runCatching { b.write(x) } }
        override fun write(x: ByteArray, off: Int, len: Int) { runCatching { a.write(x, off, len) }; runCatching { for (i in off until off + len) b.write(x[i].toInt()) } }
        override fun flush() { runCatching { a.flush() }; runCatching { b.flush() } }
    }
}
