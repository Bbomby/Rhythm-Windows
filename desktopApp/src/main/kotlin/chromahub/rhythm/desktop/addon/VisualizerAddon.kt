// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.addon

import androidx.compose.runtime.Composable
import chromahub.rhythm.desktop.AppModel

/**
 * The optional visualizer add-on (MilkDrop-style visualizer, scenes and layers). Rhythm's core builds and runs without
 * it; when the add-on's sources are present (desktopApp/src/viz, native/rhythm-viz) the build includes them and
 * Rhythm finds it here by name.
 */
interface VisualizerAddon {
    /** Starts following the player (called once the app model is ready). */
    fun start()
    /** The Layers page. */
    @Composable fun LayersPage()
    /** Opens the visualizer window. */
    fun openWindow()

    companion object {
        fun load(app: AppModel): VisualizerAddon? = runCatching {
            Class.forName("chromahub.rhythm.desktop.viz.VisualizerAddonImpl").getConstructor(AppModel::class.java).newInstance(app) as VisualizerAddon
        }.getOrNull()
    }
}
