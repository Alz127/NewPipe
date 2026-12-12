// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.util.ThemeHelper

class PlaylistImportModel(app: Application) : AndroidViewModel(app) {
    val busy = MutableLiveData(false)
    val result = MutableLiveData<String>()
    val error = MutableLiveData<String>()
    var file: Uri? = null
    var filename = ""
    var pasted = ""
    var title = ""

    fun submit(jam: String?) {
        if (busy.value == true) return
        val uri = file
        val typed = pasted
        val name = title.trim().ifEmpty { filename.substringBeforeLast('.').ifEmpty { "Imported playlist" } }
        busy.value = true
        error.value = ""
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val tracks = withContext(Dispatchers.IO) {
                    val input = if (uri == null) {
                        typed
                    } else {
                        val stream = requireNotNull(app.contentResolver.openInputStream(uri)) { "Could not open the file." }
                        InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                            val buffer = CharArray(8192)
                            buildString {
                                while (true) {
                                    val size = reader.read(buffer)
                                    if (size < 0) break
                                    require(length + size <= 1024 * 1024) { "Choose a text playlist under 1 million characters." }
                                    append(buffer, 0, size)
                                }
                            }
                        }
                    }
                    val entries = PlaylistLinks.resolve(input, if (jam == null) Int.MAX_VALUE else 250)
                    if (jam == null) {
                        LocalPlaylistManager(NewPipeDatabase.getInstance(app)).createPlaylist(name, entries.map { StreamEntity(it.item()) }).blockingGet()
                    }
                    entries
                }
                if (jam == null) {
                    result.value = "Saved $name · ${tracks.size} tracks"
                } else {
                    require(JamSession.invite?.link == jam && JamSession.canAdd()) { "The room or its permissions changed." }
                    JamSession.addTracks(tracks)
                    result.value = "Sent to the shared queue"
                }
            } catch (e: Exception) {
                error.value = e.localizedMessage ?: "Import failed."
            } finally {
                busy.value = false
            }
        }
    }
}

class PlaylistImportActivity : AppCompatActivity() {
    private lateinit var model: PlaylistImportModel
    private lateinit var selected: TextView
    private lateinit var links: EditText
    private lateinit var clear: Button
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            model.file = uri
            model.filename = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "playlist.txt"
            showFile()
        }
    }
    private fun showFile() {
        selected.text = model.filename
        clear.visibility = if (model.file == null) android.view.View.GONE else android.view.View.VISIBLE
        links.isEnabled = model.file == null && model.busy.value != true
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        title = "Import playlist"
        model = ViewModelProvider(this)[PlaylistImportModel::class.java]
        val jam = intent.getStringExtra("room")
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        val name = EditText(this).apply {
            hint = "Playlist name (optional)"
            setSingleLine()
            setText(model.title)
        }
        if (jam == null) column.addView(name)
        links = EditText(this).apply {
            hint = "Paste video or playlist links"
            minLines = 3
            setText(model.pasted)
        }
        column.addView(links)
        val pick = Button(this).apply {
            text = "Choose TXT file"
            setOnClickListener { picker.launch(arrayOf("text/*", "application/octet-stream")) }
        }
        column.addView(pick)
        selected = TextView(this)
        column.addView(selected)
        clear = Button(this).apply {
            text = "Remove file"
            setOnClickListener {
                model.file = null
                model.filename = ""
                showFile()
            }
        }
        column.addView(clear)
        val submit = Button(this).apply {
            text = if (jam == null) "Save playlist" else "Add to Jam"
            setOnClickListener {
                model.title = name.text.toString()
                model.pasted = links.text.toString()
                model.submit(jam)
            }
        }
        column.addView(submit)
        val status = TextView(this)
        column.addView(status)
        model.busy.observe(this) {
            submit.isEnabled = !it
            pick.isEnabled = !it
            clear.isEnabled = !it
            name.isEnabled = !it
            showFile()
            status.text = if (it) "Importing playlist…" else model.error.value
        }
        model.error.observe(this) { status.text = it }
        model.result.observe(this) {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
            finish()
        }
        name.doAfterTextChanged { model.title = it.toString() }
    }
    override fun onPause() {
        model.pasted = links.text.toString()
        super.onPause()
    }
}
