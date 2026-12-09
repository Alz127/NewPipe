// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
import com.google.android.exoplayer2.Player.STATE_ENDED
import com.google.android.exoplayer2.Player.STATE_READY
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerIntentType
import org.schabi.newpipe.player.PlayerService
import org.schabi.newpipe.player.PlayerType
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper

/** Main-thread session state. Only immutable request parameters cross onto the I/O executors. */
object JamSession {
    const val START = "org.schabi.newpipe.jam.START"
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val extractor = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    private var token = ""
    private var code = ""
    private var endpoint = ""
    private var generation = 0
    private var failures = 0
    private var player: Player? = null
    private var loadedId: String? = null
    private var reportingEnd = false
    private var startingPlayer = false
    private val pollTask = Runnable { poll() }
    internal var listener: (() -> Unit)? = null
    internal var room: Room? = null
        private set
    internal var message = ""
        private set
    internal var connecting = false
        private set
    internal var importing = false
        private set
    internal val hasSession get() = token.isNotEmpty()
    private val credentialFile get() = AtomicFile(File(app.noBackupFilesDir, "jam-room.json"))

    internal fun open(context: Context) {
        app = context.applicationContext
        if (hasSession || connecting) return
        val saved = runCatching { JSONObject(credentialFile.readFully().toString(Charsets.UTF_8)) }.getOrNull() ?: return
        endpoint = saved.getString("endpoint")
        token = saved.getString("token")
        code = saved.getString("code")
        message = "Reconnecting to " + code
        poll()
    }

    private fun save() {
        val file = credentialFile
        val stream = file.startWrite()
        try {
            val record = JSONObject().put("endpoint", endpoint).put("token", token).put("code", code)
            stream.write(record.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    internal fun connect(server: String, join: String?) {
        if (hasSession || connecting) return
        val base = runCatching { JamApi.endpoint(server) }.getOrElse {
            report(it)
            return
        }
        connecting = true
        message = "Connecting…"
        listener?.invoke()
        val path = if (join == null) "/rooms" else "/rooms/" + join + "/join"
        request({ JamApi.fetch(base + path, body = JSONObject()) }, { reply ->
            val initial = Room.read(reply, null)
            endpoint = base
            code = initial.code
            token = reply.json.getString("token")
            save()
            connecting = false
            accept(initial)
            schedule()
        }, {
            connecting = false
            report(it)
        })
    }

    // Guard callbacks from an old connection, including lookups that finish after a leave.
    private fun request(task: () -> Reply, success: (Reply) -> Unit, error: (Exception) -> Unit) {
        val owner = generation
        network.execute {
            val result = runCatching(task)
            main.post {
                if (owner == generation) {
                    try {
                        success(result.getOrThrow())
                    } catch (e: Exception) {
                        error(e)
                    }
                }
            }
        }
    }

    private fun report(e: Throwable) {
        message = e.cause?.localizedMessage ?: e.localizedMessage ?: "Room request failed"
        Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        listener?.invoke()
    }

    private fun schedule() {
        main.removeCallbacks(pollTask)
        if (hasSession) main.postDelayed(pollTask, if (failures == 0) 650 else (650L shl failures.coerceAtMost(4)))
    }

    private fun poll() {
        if (!hasSession) return
        val state = room
        val rendering = if (state?.host == true && state.playing && player?.exoPlayer?.isPlaying == true) loadedId else null
        val target = roomUrl() + "?revision=" + (state?.revision ?: -1) + (rendering?.let { "&rendering=" + it } ?: "")
        val key = token
        request({ JamApi.fetch(target, key) }, {
            accept(Room.read(it, room))
            schedule()
        }, { e ->
            if (e is ApiError && e.status in listOf(401, 404)) {
                forget()
                report(e)
            } else {
                failures++
                message = "Reconnecting to " + code
                if (failures >= 2) player?.exoPlayer?.pause()
                listener?.invoke()
                schedule()
            }
        })
    }

    private fun roomUrl() = endpoint + "/rooms/" + code

    private fun accept(snapshot: Room) {
        val previous = room
        room = snapshot
        val refresh = failures > 0 || previous?.revision != snapshot.revision || previous.code != snapshot.code
        failures = 0
        val oldMessage = message
        message = ""
        if (player == null && !startingPlayer) {
            startingPlayer = true
            try {
                val intent = Intent(app, PlayerService::class.java).setAction(START)
                    .putExtra(PlayerService.SHOULD_START_FOREGROUND_EXTRA, true)
                ContextCompat.startForegroundService(app, intent)
            } catch (e: RuntimeException) {
                startingPlayer = false
                throw e
            }
        }
        reconcile(previous)
        if (refresh || oldMessage != message) listener?.invoke()
    }

    @JvmStatic
    fun attach(value: Player) {
        if (!hasSession) return
        player = value
        startingPlayer = false
        reconcile()
    }

    @JvmStatic
    fun owns(value: Player) = hasSession && value === player

    @JvmStatic
    fun detach(value: Player) {
        if (!owns(value)) return
        // A notification stop or a normal NewPipe playback intent releases local Jam audio.
        // Keep the credential so that opening Jam can resume the same membership.
        reset()
        listener?.invoke()
    }

    private fun reconcile(previous: Room? = null) {
        val local = player ?: return
        val state = room ?: return
        val track = state.current
        if (track == null) {
            loadedId = null
            local.exoPlayer?.pause()
            return
        }
        val desired = state.positionNow()
        if (loadedId != track.id) {
            val queue = SinglePlayQueue(track.item())
            queue.setRecovery(0, desired)
            val intent = NavigationHelper.getPlayerIntent(app, PlayerService::class.java, queue, PlayerIntentType.AllOthers)
                .putExtra(Player.PLAYER_TYPE, PlayerType.AUDIO)
                .putExtra(Player.PLAY_WHEN_READY, state.playing)
                .putExtra(Player.RESUME_PLAYBACK, false)
            val previous = local.playerType
            loadedId = track.id
            local.handleIntent(intent)
            local.handleIntentPost(previous)
            return
        }
        val exo = local.exoPlayer ?: return
        if (exo.repeatMode != REPEAT_MODE_OFF) exo.repeatMode = REPEAT_MODE_OFF
        if (exo.playbackParameters.speed != 1f) exo.setPlaybackSpeed(1f)
        if (exo.skipSilenceEnabled) exo.skipSilenceEnabled = false
        val pastEstimate = state.playing && desired >= track.duration * 1000 && exo.currentPosition >= desired
        if (!pastEstimate && exo.playbackState == STATE_READY && abs(exo.currentPosition - desired) > (if (state.playing) 750 else 150)) {
            exo.seekTo(desired)
        }
        if (exo.playbackState == STATE_ENDED && local.currentItem?.url == track.url) {
            val timelineChanged = previous?.current?.id == track.id &&
                (
                    previous.playbackEpoch != state.playbackEpoch || previous.playing != state.playing ||
                        abs(previous.positionNow() - desired) > 750
                    )
            if (timelineChanged && desired < exo.currentPosition) {
                exo.seekTo(desired)
            } else if (state.playing && state.host && !reportingEnd) {
                reportTrackEnd(state, track)
            }
        }
        if (exo.playWhenReady != state.playing) exo.playWhenReady = state.playing
    }

    private fun reportTrackEnd(state: Room, track: Track) {
        reportingEnd = true
        val data = JSONObject().put("requestId", UUID.randomUUID().toString()).put("current", track.id)
        if (state.playbackEpoch >= 0) {
            data.put("op", "ended").put("playbackEpoch", state.playbackEpoch)
        } else {
            // Earlier servers already advance at an exact end-position seek.
            data.put("op", "seek").put("position", track.duration * 1000)
        }
        val target = roomUrl() + "/commands"
        val key = token
        request({ JamApi.fetch(target, key, data) }, {
            accept(Room.read(it, room))
            reportingEnd = false
        }, {
            // Polls reconcile a racing skip and retry a lost end notification.
            reportingEnd = false
        })
    }

    @JvmStatic
    fun transport(value: Player, op: String, position: Long): Boolean {
        if (!owns(value)) return false
        if (room?.host == true) command(op, JSONObject().put("position", position.coerceAtLeast(0)))
        return true
    }

    internal fun command(op: String, args: JSONObject = JSONObject()) {
        val state = room ?: return
        val data = args.put("op", op).put("requestId", UUID.randomUUID().toString())
            .put("current", state.current?.id)
        val target = roomUrl() + "/commands"
        val key = token
        request({
            try {
                JamApi.fetch(target, key, data)
            } catch (e: IOException) {
                if (e is ApiError) throw e
                JamApi.fetch(target, key, data)
            }
        }, { accept(Room.read(it, room)) }, { report(it) })
    }

    internal fun importUrl(url: String) {
        if (importing || !hasSession) return
        val owner = generation
        importing = true
        listener?.invoke()
        extractor.execute {
            val result = runCatching { Track.resolve(url.trim()) }
            main.post {
                if (owner == generation) {
                    importing = false
                    result.fold(::addTracks, ::report)
                    listener?.invoke()
                }
            }
        }
    }

    @JvmStatic
    fun canAdd() = room?.let { it.host || it.guestAdds } == true

    @JvmStatic
    fun addPlaylist(queue: PlayQueue) {
        addTracks(queue.streams.map(Track::from))
    }

    private fun addTracks(tracks: List<Track>) {
        if (tracks.isEmpty() || tracks.size + (room?.queue?.size ?: 0) > 250) {
            report(IllegalArgumentException("Choose 1–250 tracks within the remaining room capacity"))
            return
        }
        command("add", JSONObject().put("tracks", JSONArray(tracks.map { it.json() })))
    }

    internal fun leave() {
        val target = roomUrl() + if (room?.host == true) "/end" else "/leave"
        val key = token
        request({ JamApi.fetch(target, key, JSONObject()) }, { forget() }, {
            if (it is ApiError && it.status in listOf(401, 404)) forget() else report(it)
        })
    }

    internal fun forget() {
        val service = player?.service
        reset()
        credentialFile.delete()
        service?.destroyPlayerAndStopService()
        listener?.invoke()
    }

    private fun reset() {
        generation++
        main.removeCallbacks(pollTask)
        token = ""
        code = ""
        room = null
        player = null
        startingPlayer = false
        loadedId = null
        reportingEnd = false
        failures = 0
        connecting = false
        importing = false
        message = ""
    }
}
