// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop stand-in: opens file paths and file: URIs.
package android.content

import java.io.File
import java.io.InputStream

class ContentResolver {
    fun openInputStream(uri: android.net.Uri): InputStream? {
        val s = uri.toString()
        val f = if (s.startsWith("file:")) File(java.net.URI(s)) else File(s)
        return if (f.isFile) f.inputStream() else null
    }
}
