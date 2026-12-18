// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.platform

import java.io.File

/** Where Rhythm for Windows keeps its files: %APPDATA%\Rhythm (settings) and %LOCALAPPDATA%\Rhythm (cache). */
object AppDirs {
    val config: File by lazy { dir(System.getenv("APPDATA"), "Rhythm") }
    val cache: File by lazy { dir(System.getenv("LOCALAPPDATA"), "Rhythm\\cache") }
    val prefs: File by lazy { File(config, "prefs").apply { mkdirs() } }
    val songs: File by lazy { File(cache, "songs").apply { mkdirs() } }
    val art: File by lazy { File(cache, "art").apply { mkdirs() } }

    private fun dir(base: String?, sub: String): File =
        File(base ?: (System.getProperty("user.home") + "\\AppData\\Roaming"), sub).apply { mkdirs() }
}
