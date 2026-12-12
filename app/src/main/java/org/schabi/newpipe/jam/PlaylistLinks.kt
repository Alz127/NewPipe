// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

internal object PlaylistLinks {
    private val link = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<String> {
        val urls = text.lineSequence().filterNot { it.trimStart().startsWith("#") }
            .flatMap { line -> link.findAll(line).map { it.value } }.toList()
        require(urls.isNotEmpty()) { "Paste a video or playlist link, or choose a text file containing links." }
        return urls
    }

    fun resolve(text: String, limit: Int = Int.MAX_VALUE): List<Track> {
        val tracks = mutableListOf<Track>()
        for ((index, url) in parse(text).withIndex()) {
            val batch = try {
                Track.resolve(url, limit - tracks.size)
            } catch (e: Exception) {
                throw IllegalArgumentException("Link ${index + 1}: " + (e.localizedMessage ?: "Could not load this link"), e)
            }
            require(batch.size <= limit - tracks.size) { "The Jam queue holds at most $limit tracks." }
            tracks.addAll(batch)
        }
        require(tracks.isNotEmpty()) { "This playlist has no playable videos." }
        return tracks
    }
}
