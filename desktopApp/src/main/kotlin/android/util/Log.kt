// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop stand-in for android.util.Log, so shared Android sources compile unchanged on the JVM.
package android.util

object Log {
    @Volatile var minLevel = 4 // INFO
    private fun out(level: Int, tag: String?, msg: String?, tr: Throwable?): Int {
        if (level < minLevel) return 0
        val l = "VDIWE"[(level - 2).coerceIn(0, 4)]
        System.err.println("$l/$tag: $msg")
        tr?.printStackTrace()
        return 0
    }
    @JvmStatic fun v(tag: String?, msg: String?, tr: Throwable? = null) = out(2, tag, msg, tr)
    @JvmStatic fun d(tag: String?, msg: String?, tr: Throwable? = null) = out(3, tag, msg, tr)
    @JvmStatic fun i(tag: String?, msg: String?, tr: Throwable? = null) = out(4, tag, msg, tr)
    @JvmStatic fun w(tag: String?, msg: String?, tr: Throwable? = null) = out(5, tag, msg, tr)
    @JvmStatic fun w(tag: String?, tr: Throwable?) = out(5, tag, tr?.message, tr)
    @JvmStatic fun e(tag: String?, msg: String?, tr: Throwable? = null) = out(6, tag, msg, tr)
    @JvmStatic fun isLoggable(tag: String?, level: Int) = level >= minLevel
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
}
