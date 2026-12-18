// SPDX-License-Identifier: GPL-3.0-or-later
package androidx.core.net

fun String.toUri(): android.net.Uri = android.net.Uri.parse(this)
