// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop stand-in for androidx.core.content.edit { }.
package androidx.core.content

import android.content.SharedPreferences

inline fun SharedPreferences.edit(commit: Boolean = false, action: SharedPreferences.Editor.() -> Unit) {
    val editor = edit()
    action(editor)
    if (commit) editor.commit() else editor.apply()
}
