// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.exoplayer2.ui.PlayerView
import java.util.Locale
import org.json.JSONObject
import org.schabi.newpipe.R

class JamActivity : AppCompatActivity() {
    companion object {
        @JvmStatic
        fun forVideo(context: Context, queue: org.schabi.newpipe.player.playqueue.PlayQueue, position: Long, playing: Boolean): Intent {
            val key = org.schabi.newpipe.util.SerializedCache.getInstance().put(queue, org.schabi.newpipe.player.playqueue.PlayQueue::class.java)
            return Intent(context, JamActivity::class.java).putExtra("videoQueue", key).putExtra("position", position).putExtra("playing", playing)
        }
    }
    private val mint = android.graphics.Color.rgb(95, 239, 166)
    private val ink = android.graphics.Color.rgb(17, 23, 23)
    private fun dp(size: Int) = (size * resources.displayMetrics.density).toInt()
    private fun pill(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(26).toFloat()
        setColor(color)
    }
    private lateinit var column: LinearLayout
    private lateinit var scroll: ScrollView
    private var seek: SeekBar? = null
    private var elapsed: TextView? = null
    private var dragging = false
    private var video: PlayerView? = null
    private val nearby by lazy { JamScanner(applicationContext) { render() } }
    private var radioAction = ""
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty() && grants.values.all { it }) radio(radioAction) else notice("Allow nearby-device access to use Bluetooth Jams.")
    }
    private val timer = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            video?.let { if (it.player !== JamSession.videoPlayer) it.player = JamSession.videoPlayer }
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
    private val renderListener: () -> Unit = {
        acceptInvitation()
        render()
    }
    private val prefs get() = getSharedPreferences("jam-server", Context.MODE_PRIVATE)
    private var serverDraft = ""
    private var codeDraft = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Jam"
        serverDraft = savedInstanceState?.getString("server") ?: prefs.getString("url", "http://127.0.0.1:8787").orEmpty()
        codeDraft = savedInstanceState?.getString("code").orEmpty()
        radioAction = savedInstanceState?.getString("radio").orEmpty()
        scroll = ScrollView(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            val inset = (18 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        scroll.addView(column)
        scroll.background = pill(ink)
        setContentView(scroll)
        window.setGravity(android.view.Gravity.BOTTOM)
        window.setLayout(-1, (resources.displayMetrics.heightPixels * 0.85).toInt())
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.48f)
    }

    override fun onStart() {
        super.onStart()
        JamSession.isVideoVisible = true
        JamSession.listener = renderListener
        JamSession.open(this)
        acceptInvitation()
        render()
        tick.run()
    }

    override fun onStop() {
        JamSession.isVideoVisible = false
        video?.player = null
        nearby.stop()
        timer.removeCallbacks(tick)
        if (JamSession.listener === renderListener) JamSession.listener = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveDraft()
        outState.putString("server", serverDraft)
        outState.putString("code", codeDraft)
        outState.putString("radio", radioAction)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(next: Intent) {
        super.onNewIntent(next)
        setIntent(next)
        JamSession.open(this)
        acceptInvitation()
    }

    private fun acceptInvitation() {
        val link = intent.dataString ?: return
        if (JamSession.room == null && (JamSession.hasSession || JamSession.connecting)) return
        intent.data = null
        runCatching { join(JamInvite.fromAppLink(link)) }.onFailure { notice("Invalid Jam invitation.") }
    }

    private fun join(target: JamInvite, nearbyKey: String? = null) {
        if (JamSession.hasSession || JamSession.connecting) {
            if (JamSession.invite != target) notice("Leave your current Jam before joining another.")
            return
        }
        nearby.stop()
        serverDraft = target.server
        codeDraft = target.code
        prefs.edit().putString("url", serverDraft).apply()
        JamSession.connect(target.server, target.code, nearbyKey)
    }

    private fun notice(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()

    private fun radio(action: String) {
        radioAction = action
        val needed = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(
                android.Manifest.permission.BLUETOOTH_CONNECT,
                if (action == "share") android.Manifest.permission.BLUETOOTH_ADVERTISE else android.Manifest.permission.BLUETOOTH_SCAN
            )
        } else if (action == "scan") {
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            emptyArray()
        }
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            permissions.launch(needed)
            return
        }
        runCatching {
            if (action == "share") JamSession.shareNearby() else nearby.start()
        }.onFailure { notice(it.localizedMessage ?: "Bluetooth is unavailable.") }
    }

    private fun saveDraft() {
        column.findViewWithTag<EditText>("server")?.let { serverDraft = it.text.toString() }
        column.findViewWithTag<EditText>("code")?.let { codeDraft = it.text.toString() }
    }

    private fun label(value: String, size: Float = 16f) = TextView(this).also {
        it.text = value
        it.setTextColor(if (size >= 20) -1 else 0xffcedbd4.toInt())
        if (size >= 20) it.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        it.setPadding(0, dp(6), 0, dp(4))
        it.textSize = size
        column.addView(it)
    }

    private fun button(value: String, parent: LinearLayout = column, enabled: Boolean = true, action: () -> Unit) = Button(this).also {
        it.text = value
        it.isAllCaps = false
        it.backgroundTintList = null
        val primary = value in listOf("Play", "Pause", "Start a Jam", "Host a Jam")
        it.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff), pill(if (primary) mint else 0xff273731.toInt()), null)
        it.setTextColor(if (primary) ink else -1)
        it.alpha = if (enabled) 1f else 0.45f
        it.isEnabled = enabled
        it.setOnClickListener { action() }
        val params = if (parent === column) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, dp(56), 1f)
        params.setMargins(dp(2), dp(4), dp(2), dp(4))
        parent.addView(it, params)
    }

    private fun row() = LinearLayout(this).also { column.addView(it) }

    private fun render() {
        saveDraft()
        video?.player = null
        video = null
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
            val role = if (room.host) {
                "Host"
            } else if (JamSession.controllerOnly) {
                "Nearby controller"
            } else {
                "Guest"
            }
            label(role + " · " + if (room.guestAdds) "Everyone can add tracks" else "Only the host can add tracks")
            if (room.current != null && !JamSession.controllerOnly) {
                video = PlayerView(this).apply {
                    useController = false
                    player = JamSession.videoPlayer
                    column.addView(this, LinearLayout.LayoutParams(-1, (resources.displayMetrics.widthPixels * 0.53).toInt()))
                }
            }
            if (room.current != null) transport(room)
            button("Share Jam link") {
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, JamSession.invite?.link),
                        null
                    )
                )
            }
            if (room.host) {
                button(if (JamSession.sharingNearby) "Stop nearby sharing" else "Make Jam discoverable") { radio("share") }
            }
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
            setTextColor(-1)
            setHintTextColor(0xffa3b7ab.toInt())
            setText(serverDraft)
            contentDescription = "Room server"
        }
        column.addView(server)
        val enabled = !JamSession.connecting
        fun connect(code: String?) {
            val address = server.text.toString().trim()
            prefs.edit().putString("url", address).apply()
            val queue = intent.getStringExtra("videoQueue")?.let {
                org.schabi.newpipe.util.SerializedCache.getInstance().get(it, org.schabi.newpipe.player.playqueue.PlayQueue::class.java)
            }
            JamSession.connect(address, code, onHost = {
                if (queue != null) JamSession.startFromVideo(queue, intent.getLongExtra("position", 0), intent.getBooleanExtra("playing", true))
            })
        }
        button(if (intent.hasExtra("videoQueue")) "Start a Jam" else "Host a Jam", enabled = enabled) { connect(null) }
        val code = EditText(this).apply {
            tag = "code"
            setSingleLine()
            setTextColor(-1)
            setHintTextColor(0xffa3b7ab.toInt())
            hint = "Five-character room code"
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(5))
            setText(codeDraft)
        }
        column.addView(code)
        button("Join room", enabled = enabled) {
            val input = code.text.toString().trim().uppercase(Locale.ROOT)
            if (!Regex("[A-HJ-NP-Z2-9]{5}").matches(input)) code.error = "Enter the five-character code" else connect(input)
        }
        button("Find nearby Jams", enabled = enabled) { radio("scan") }
        if (nearby.status.isNotEmpty()) label(nearby.status)
        nearby.rooms.values.forEach { found ->
            val name = found.name?.let { " · $it" }.orEmpty()
            button("Control nearby room " + found.code + name, enabled = enabled) {
                runCatching { nearby.read(found, ::join) }.onFailure { notice(it.localizedMessage ?: "Bluetooth connection failed.") }
            }
        }
        button("Import a saved playlist") { startActivity(Intent(this, PlaylistImportActivity::class.java)) }
    }

    private fun transport(room: Room) {
        val track = requireNotNull(room.current)
        label(track.title, 22f)
        label(track.artist)
        elapsed = label(time(room.positionNow() / 1000) + " / " + time(track.duration))
        seek = SeekBar(this).also { bar ->
            bar.contentDescription = "Playback position"
            bar.progressTintList = android.content.res.ColorStateList.valueOf(mint)
            bar.thumbTintList = android.content.res.ColorStateList.valueOf(mint)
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
        val actions = row().apply { gravity = android.view.Gravity.CENTER }
        fun control(name: String, icon: Int, primary: Boolean = false, available: Boolean = true, action: () -> Unit) {
            val size = dp(if (primary) 60 else 48)
            val view = android.widget.ImageButton(this).apply {
                contentDescription = name
                setImageResource(icon)
                setColorFilter(if (primary) ink else mint)
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff), pill(if (primary) mint else ink), null)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                isEnabled = available
                alpha = if (available) 1f else 0.35f
                setOnClickListener { action() }
            }
            actions.addView(view, LinearLayout.LayoutParams(size, size))
        }
        if (room.host || (JamSession.controllerOnly && room.guestAdds)) {
            control("Previous", R.drawable.ic_previous, available = room.index > 0) { JamSession.command("previous") }
            control(if (room.playing) "Pause" else "Play", if (room.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, true) { JamSession.command(if (room.playing) "pause" else "play") }
            control("Next", R.drawable.ic_next, available = room.index + 1 < room.queue.size) { JamSession.command("next") }
            if (room.host) {
                control("Stop", R.drawable.ic_jam_stop) {
                    JamSession.command("pause") {
                        if (JamSession.room?.current?.id == track.id) JamSession.command("seek", JSONObject().put("position", 0))
                    }
                }
            }
        } else {
            label(if (room.playing) "Playing with host" else "Paused by host")
        }
        if (!JamSession.controllerOnly) {
            control(if (JamSession.muted) "Unmute this phone" else "Mute this phone", if (JamSession.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up) {
                JamSession.toggleMute()
                render()
            }
        }
    }
    private fun importDialog() {
        val link = EditText(this).apply {
            hint = "Track or playlist URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("Add to shared queue").setView(link)
            .setNeutralButton("Import links or TXT") { _, _ ->
                startActivity(Intent(this, PlaylistImportActivity::class.java).putExtra("room", JamSession.invite?.link))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Add") { _, _ -> JamSession.importUrl(link.text.toString()) }.show()
    }

    private fun time(seconds: Long) = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
