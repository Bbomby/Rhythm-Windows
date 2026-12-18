// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.data

/** A playable song on desktop. [source] says where the audio file comes from. */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artUrl: String?,
    val source: Source,
    val sampleRate: Int? = null,
    val codec: String? = null,
    val genre: String? = null,
    val year: Int? = null,
) {
    sealed interface Source {
        /** Navidrome/Subsonic song id; downloaded to the cache before playing. */
        data class Navidrome(val songId: String, val suffix: String?) : Source
        /** A file on disk or a share (X:\, \\techsyn\music). */
        data class LocalFile(val path: String) : Source
        /** A saved Auto DJ mix (the phone's automixes JSON); its songs come from Navidrome. */
        data class Mix(val path: String) : Source
    }
}
