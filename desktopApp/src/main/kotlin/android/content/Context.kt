// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop stand-in for android.content.Context: only what shared sources use.
package android.content

abstract class Context {
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
    open val applicationContext: Context get() = this
    open val filesDir: java.io.File get() = throw UnsupportedOperationException("filesDir")
    open val contentResolver: ContentResolver = ContentResolver()
    companion object {
        const val MODE_PRIVATE = 0
    }
}
