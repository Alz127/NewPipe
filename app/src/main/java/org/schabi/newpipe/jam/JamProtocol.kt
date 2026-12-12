// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import android.os.SystemClock
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.StreamingService.LinkType
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.util.ExtractorHelper

internal data class Track(
    val id: String,
    val service: Int,
    val url: String,
    val title: String,
    val artist: String,
    val duration: Long,
    val type: StreamType
) {
    fun json() = JSONObject().put("service", service).put("url", url).put("title", title)
        .put("artist", artist).put("duration", duration).put("type", type.name)

    fun item() = StreamInfoItem(service, url, title, type).also {
        it.duration = duration
        it.uploaderName = artist
    }

    companion object {
        fun read(json: JSONObject) = Track(
            json.getString("id"),
            json.getInt("service"),
            json.getString("url"),
            json.getString("title"),
            json.getString("artist"),
            json.getLong("duration"),
            StreamType.valueOf(json.getString("type"))
        )

        fun from(item: PlayQueueItem) = Track(
            "",
            item.serviceId,
            item.url,
            item.title,
            item.uploader,
            item.duration,
            item.streamType
        )

        fun resolve(url: String, limit: Int): List<Track> {
            val service = NewPipe.getServiceByUrl(url)
            val id = service.serviceId
            if (service.getLinkTypeByUrl(url) == LinkType.STREAM) {
                val info = ExtractorHelper.getStreamInfo(id, url, false).blockingGet()
                return listOf(from(PlayQueueItem(info)))
            }
            require(service.getLinkTypeByUrl(url) == LinkType.PLAYLIST) { "Enter a track or playlist link" }
            val info = ExtractorHelper.getPlaylistInfo(id, url, false).blockingGet()
            val items = info.relatedItems.toMutableList()
            var page = info.nextPage
            while (Page.isValid(page)) {
                require(items.size < limit) { "Playlist exceeds the remaining queue capacity" }
                val more = ExtractorHelper.getMorePlaylistItems(id, url, page).blockingGet()
                items.addAll(more.items)
                page = more.nextPage
            }
            return items.map { Track("", id, it.url, it.name, it.uploaderName.orEmpty(), it.duration, it.streamType) }
        }
    }
}

internal class ApiError(val status: Int, message: String) : IOException(message)

internal data class Reply(val json: JSONObject, val observedAt: Long)

internal object JamApi {
    fun endpoint(value: String): String {
        val uri = URI(value.trim().trimEnd('/'))
        require(
            uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null &&
                (uri.scheme == "https" || (uri.scheme == "http" && uri.host in listOf("127.0.0.1", "localhost")))
        ) { "Use an HTTPS server address, or HTTP on localhost for USB testing" }
        return uri.toString()
    }

    fun fetch(url: String, token: String = "", body: JSONObject? = null): Reply {
        val conn = URL(url).openConnection() as HttpURLConnection
        val start = SystemClock.elapsedRealtime()
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer " + token)
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ApiError(code, runCatching { JSONObject(text).getString("error") }.getOrDefault("Server returned HTTP " + code))
            return Reply(JSONObject(text), start + (SystemClock.elapsedRealtime() - start) / 2)
        } finally {
            conn.disconnect()
        }
    }
}

internal data class Room(
    val code: String,
    val host: Boolean,
    val guestAdds: Boolean,
    val shuffled: Boolean,
    val playbackEpoch: Long,
    val nearbyKey: String,
    val revision: Long,
    val queue: List<Track>,
    val index: Int,
    val playing: Boolean,
    val position: Long,
    val observedAt: Long
) {
    val current get() = queue.getOrNull(index)

    fun positionNow(): Long {
        val elapsed = if (playing) (SystemClock.elapsedRealtime() - observedAt).coerceAtLeast(0) else 0
        return (position + elapsed).coerceIn(0, (current?.duration ?: 0) * 1000)
    }

    companion object {
        fun read(reply: Reply, previous: Room?): Room {
            val json = reply.json
            val array: JSONArray? = json.optJSONArray("queue")
            val queue = if (array == null) requireNotNull(previous).queue else List(array.length()) { Track.read(array.getJSONObject(it)) }
            return Room(
                json.getString("code"), json.getBoolean("host"), json.getBoolean("guestAdds"),
                json.optBoolean("shuffled"), json.optLong("playbackEpoch", -1),
                json.optString("nearbyKey"),
                json.getLong("revision"), queue, json.getInt("index"), json.getBoolean("playing"),
                json.getLong("position"), reply.observedAt
            )
        }
    }
}
