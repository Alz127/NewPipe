// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale
import org.json.JSONObject
import org.schabi.newpipe.util.ThemeHelper

class JamActivity : AppCompatActivity() {
    private lateinit var column: LinearLayout
    private lateinit var scroll: ScrollView
    private var seek: SeekBar? = null
    private var elapsed: TextView? = null
    private var dragging = false
    private val timer = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val state = JamSession.room
            if (!dragging && state != null) {
                val seconds = (state.positionNow() / 1000).toInt()
                if (seek?.progress != seconds) seek?.progress = seconds
                val display = time(seconds.toLong()) + " / " + time(state.current?.duration ?: 0)
                if (elapsed?.text != display) elapsed?.text = display
            }
            timer.postDelayed(this, 500)
        }
    }
    private val renderListener: () -> Unit = { render() }
    private val prefs get() = getSharedPreferences("jam-server", Context.MODE_PRIVATE)
    private var serverDraft = ""
    private var codeDraft = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        title = "Jam"
        serverDraft = savedInstanceState?.getString("server") ?: prefs.getString("url", "http://127.0.0.1:8787").orEmpty()
        codeDraft = savedInstanceState?.getString("code").orEmpty()
        scroll = ScrollView(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            val inset = (18 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        scroll.addView(column)
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        JamSession.listener = renderListener
        JamSession.open(this)
        render()
        tick.run()
    }

    override fun onStop() {
        timer.removeCallbacks(tick)
        if (JamSession.listener === renderListener) JamSession.listener = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveDraft()
        outState.putString("server", serverDraft)
        outState.putString("code", codeDraft)
        super.onSaveInstanceState(outState)
    }

    private fun saveDraft() {
        column.findViewWithTag<EditText>("server")?.let { serverDraft = it.text.toString() }
        column.findViewWithTag<EditText>("code")?.let { codeDraft = it.text.toString() }
    }

    private fun label(value: String, size: Float = 16f) = TextView(this).also {
        it.text = value
        it.textSize = size
        column.addView(it)
    }

    private fun button(value: String, parent: LinearLayout = column, enabled: Boolean = true, action: () -> Unit) = Button(this).also {
        it.text = value
        it.isAllCaps = false
        it.isEnabled = enabled
        it.setOnClickListener { action() }
        if (parent === column) parent.addView(it) else parent.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun row() = LinearLayout(this).also { column.addView(it) }

    private fun render() {
        saveDraft()
        column.removeAllViews()
        seek = null
        elapsed = null
        dragging = false
        val room = JamSession.room
        if (room == null) {
            label("Listen together", 28f)
            if (!JamSession.hasSession) lobby()
        } else {
            label("Room " + room.code, 28f)
            val role = if (room.host) "Host" else "Guest"
            label(role + " · " + if (room.guestAdds) "Everyone can add tracks" else "Only the host can add tracks")
            button("Share room code") {
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "Join my Jam in Listen Room with code " + room.code + " on " + prefs.getString("url", serverDraft)),
                        null
                    )
                )
            }
            if (room.current != null) transport(room)
            if (room.host || room.guestAdds) button(if (JamSession.importing) "Importing…" else "Add track or playlist", enabled = !JamSession.importing) { importDialog() }
            if (room.host) {
                if (room.playbackEpoch >= 0) {
                    button(if (room.shuffled) "Shuffle on · switch to normal" else "Shuffle upcoming tracks") {
                        JamSession.command("shuffle", JSONObject().put("enabled", !room.shuffled))
                    }
                }
                button(if (room.guestAdds) "Lock guest controls" else "Allow guest controls") {
                    JamSession.command("guestAdds", JSONObject().put("enabled", !room.guestAdds))
                }
            }
            label("Shared queue · " + room.queue.size, 20f)
            if (room.queue.isEmpty()) label("Add a track or import a playlist to start listening.")
            room.queue.forEachIndexed { index, track ->
                val item = label((if (index == room.index) "▶  " else "") + track.title + "\n" + track.artist + " · " + time(track.duration))
                item.setPadding(0, 12, 0, 12)
                if (room.host) {
                    item.setOnClickListener {
                        AlertDialog.Builder(this).setTitle(track.title).setItems(arrayOf("Select this track", "Remove from queue")) { _, which ->
                            JamSession.command(if (which == 0) "select" else "remove", JSONObject().put("target", track.id))
                        }.show()
                    }
                }
            }
            val leave = if (room.host) "End room" else "Leave room"
            button(leave) {
                AlertDialog.Builder(this).setMessage(if (room.host) "End this Jam for everyone?" else "Leave this Jam?")
                    .setNegativeButton(android.R.string.cancel, null).setPositiveButton(leave) { _, _ -> JamSession.leave() }.show()
            }
        }
        if (JamSession.message.isNotEmpty()) label(JamSession.message)
        if (JamSession.hasSession && JamSession.message.startsWith("Reconnecting")) {
            button("Disconnect this device") { JamSession.forget() }
        }
    }

    private fun lobby() {
        label("Room server")
        val server = EditText(this).apply {
            tag = "server"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(serverDraft)
            contentDescription = "Room server"
        }
        column.addView(server)
        val enabled = !JamSession.connecting
        fun connect(code: String?) {
            val address = server.text.toString().trim()
            prefs.edit().putString("url", address).apply()
            JamSession.connect(address, code)
        }
        button("Host a Jam", enabled = enabled) { connect(null) }
        val code = EditText(this).apply {
            tag = "code"
            setSingleLine()
            hint = "Five-character room code"
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(5))
            setText(codeDraft)
        }
        column.addView(code)
        button("Join room", enabled = enabled) {
            val input = code.text.toString().trim().uppercase(Locale.ROOT)
            if (!Regex("[A-HJ-NP-Z2-9]{5}").matches(input)) code.error = "Enter the five-character code" else connect(input)
        }
    }

    private fun transport(room: Room) {
        val track = requireNotNull(room.current)
        label(track.title, 22f)
        label(track.artist)
        elapsed = label(time(room.positionNow() / 1000) + " / " + time(track.duration))
        seek = SeekBar(this).also { bar ->
            bar.contentDescription = "Playback position"
            bar.max = track.duration.toInt()
            bar.progress = (room.positionNow() / 1000).toInt()
            bar.isEnabled = room.host
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar) {
                    dragging = true
                }
                override fun onProgressChanged(sb: SeekBar, progress: Int, user: Boolean) {
                    if (user) elapsed?.text = time(progress.toLong()) + " / " + time(track.duration)
                }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    dragging = false
                    JamSession.command("seek", JSONObject().put("position", sb.progress * 1000L))
                }
            })
            column.addView(bar)
        }
        if (room.host) {
            val actions = row()
            button("Previous", actions, room.index > 0) { JamSession.command("previous") }
            button(if (room.playing) "Pause" else "Play", actions) { JamSession.command(if (room.playing) "pause" else "play") }
            button("Next", actions, room.index + 1 < room.queue.size) { JamSession.command("next") }
        } else {
            label(if (room.playing) "Playing with host" else "Paused by host")
        }
    }

    private fun importDialog() {
        val link = EditText(this).apply {
            hint = "Track or playlist URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("Add to shared queue").setView(link)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Add") { _, _ -> JamSession.importUrl(link.text.toString()) }.show()
    }

    private fun time(seconds: Long) = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
