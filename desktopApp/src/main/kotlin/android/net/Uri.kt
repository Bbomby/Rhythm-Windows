// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop stand-in for android.net.Uri: a string; file paths and file: URIs are what desktop uses.
package android.net

class Uri private constructor(private val s: String) {
    override fun toString() = s
    override fun equals(other: Any?) = other is Uri && other.s == s
    override fun hashCode() = s.hashCode()
    companion object {
        @JvmStatic fun parse(s: String) = Uri(s)
    }
}
