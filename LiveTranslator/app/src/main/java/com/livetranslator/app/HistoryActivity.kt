package com.livetranslator.app

import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.livetranslator.app.databinding.ActivityHistoryBinding
import com.livetranslator.app.databinding.ItemHistoryBinding
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lists saved sessions; opening one shows its captions with export and delete. */
class HistoryActivity : AppCompatActivity() {
    private class Row(val title: String, val body: String, val onClick: (() -> Unit)?)

    private lateinit var views: ActivityHistoryBinding
    private val adapter = Rows()
    private var openSession: Long? = null

    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val session = openSession
        if (uri != null && session != null) writeTo(uri, session)
    }

    private val backToList = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = show(null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        views = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(views.root)
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = bars.top, bottom = bars.bottom, left = bars.left, right = bars.right)
            insets
        }
        views.list.layoutManager = LinearLayoutManager(this)
        views.list.adapter = adapter
        views.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        views.toolbar.inflateMenu(R.menu.history)
        views.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.export) export.launch(getString(R.string.export_file, openSession)) else confirmDelete()
            true
        }
        onBackPressedDispatcher.addCallback(this, backToList)
        show(savedInstanceState?.getLong(KEY_SESSION, 0)?.takeIf { it != 0L })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_SESSION, openSession ?: 0)
    }

    private fun show(session: Long?) {
        openSession = session
        backToList.isEnabled = session != null
        views.toolbar.menu.setGroupVisible(R.id.session_actions, session != null)
        val store = HistoryStore.get(this)
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                if (session == null) {
                    store.sessions().map {
                        Row("${format(it.startMillis)} · ${getString(R.string.caption_count, it.count)}", it.preview) { show(it.id) }
                    }
                } else {
                    store.records(session).map {
                        Row("${format(it.timeMillis)}\n${it.source}", it.translation, null)
                    }
                }
            }
            if (openSession != session) return@launch
            adapter.rows = rows
            views.empty.isVisible = rows.isEmpty()
            views.list.scrollToPosition(0)
        }
    }

    private fun writeTo(uri: Uri, session: Long) {
        val store = HistoryStore.get(this)
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    val text = Exporter.toText(store.records(session))
                    val output = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
                    output.use { it.write(text.toByteArray()) }
                    true
                } catch (e: IOException) {
                    Log.e("Cannot export history", e)
                    false
                }
            }
            val message = if (saved) R.string.export_done else R.string.export_failed
            Toast.makeText(this@HistoryActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete() {
        val session = openSession ?: return
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.delete_question)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                val store = HistoryStore.get(this)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { store.delete(session) }
                    show(null)
                }
            }
            .show()
    }

    private fun format(millis: Long): String = DateUtils.formatDateTime(
        this, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE,
    )

    private class Rows : RecyclerView.Adapter<Rows.Holder>() {
        class Holder(val views: ItemHistoryBinding) : RecyclerView.ViewHolder(views.root)

        var rows: List<Row> = emptyList()
            @android.annotation.SuppressLint("NotifyDataSetChanged") // The whole list is replaced.
            set(value) {
                field = value
                notifyDataSetChanged()
            }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            holder.views.title.text = row.title
            holder.views.body.text = row.body
            holder.views.body.isVisible = row.body.isNotEmpty()
            holder.views.root.setOnClickListener(row.onClick?.let { click -> { click() } })
            holder.views.root.isClickable = row.onClick != null
        }
    }

    private companion object {
        const val KEY_SESSION = "session"
    }
}
