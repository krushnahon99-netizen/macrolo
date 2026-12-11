package com.stepreplay.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_RENAME_ID = "rename_id"
        private val REPEAT_CHOICES = intArrayOf(1, 2, 3, 5, 10, 25, 50, 100)
    }

    private lateinit var statusCard: View
    private lateinit var recordButton: MaterialButton
    private lateinit var tips: TextView
    private lateinit var emptyText: TextView
    private lateinit var adapter: MacroAdapter

    private val serviceListener: () -> Unit = { runOnUiThread { refresh() } }

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(::writeBackup)
    }

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::readBackup)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusCard = findViewById(R.id.statusCard)
        recordButton = findViewById(R.id.recordButton)
        tips = findViewById(R.id.tips)
        emptyText = findViewById(R.id.emptyText)
        val versionName = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        findViewById<TextView>(R.id.version).text = getString(R.string.version_label, versionName ?: "?")

        adapter = MacroAdapter(onRun = ::run, onMore = ::showMenu)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<MaterialButton>(R.id.statusButton).setOnClickListener { openAccessibilitySettings() }
        findViewById<MaterialButton>(R.id.backupButton).setOnClickListener { showBackupMenu(it) }
        recordButton.setOnClickListener {
            val service = MacroService.instance
            if (service == null) openAccessibilitySettings() else service.startRecording()
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        MacroService.addListener(serviceListener)
        refresh()
    }

    override fun onPause() {
        MacroService.removeListener(serviceListener)
        super.onPause()
    }

    private fun refresh() {
        val enabled = MacroService.instance != null
        statusCard.visibility = if (enabled) View.GONE else View.VISIBLE
        tips.visibility = if (enabled) View.VISIBLE else View.GONE
        recordButton.alpha = if (enabled) 1f else 0.5f
        val macros = MacroStore.load(this)
        adapter.submit(macros)
        emptyText.visibility = if (macros.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun handleIntent(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_RENAME_ID) ?: return
        intent.removeExtra(EXTRA_RENAME_ID)
        MacroStore.get(this, id)?.let { promptRename(it, isNew = true) }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun run(macro: Macro) {
        val service = MacroService.instance
        when {
            service == null -> openAccessibilitySettings()
            macro.steps.isEmpty() -> toast("This task has no steps")
            service.mode != MacroService.Mode.IDLE -> toast("Another task is running")
            else -> service.play(macro)
        }
    }

    private fun showBackupMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Back up all tasks to a file")
            menu.add(0, 2, 1, "Restore tasks from a file")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startBackup()
                    2 -> openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                }
                true
            }
        }.show()
    }

    private fun startBackup() {
        if (MacroStore.load(this).isEmpty()) {
            toast("There are no tasks to back up yet")
            return
        }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        saveBackup.launch("replay-tasks-$date.json")
    }

    private fun writeBackup(uri: Uri) {
        val count = MacroStore.load(this).size
        val ok = runCatching {
            contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(MacroStore.exportBackup(this)) }
        }.isSuccess
        toast(if (ok) "Backed up $count task(s)" else "Could not save the backup file")
    }

    private fun readBackup(uri: Uri) {
        val result = runCatching {
            val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            MacroStore.importBackup(this, text)
        }
        result.onSuccess { count ->
            refresh()
            toast(if (count == 0) "The backup has no tasks" else "Restored $count task(s)")
        }
        result.onFailure { toast("This file is not a Replay backup") }
    }

    private fun showMenu(macro: Macro, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Rename")
            menu.add(0, 2, 1, "View and edit steps")
            menu.add(0, 3, 2, "Repeat: ${macro.repeat}x")
            menu.add(0, 6, 3, "Speed: ${Speed.label(macro.speed)}")
            menu.add(0, 4, 4, "Add to Home screen")
            menu.add(0, 5, 5, "Delete")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> promptRename(macro, isNew = false)
                    2 -> showSteps(macro)
                    3 -> chooseRepeat(macro)
                    6 -> chooseSpeed(macro)
                    4 -> pinShortcut(macro)
                    5 -> confirmDelete(macro)
                }
                true
            }
        }.show()
    }

    private fun promptRename(macro: Macro, isNew: Boolean) {
        val input = EditText(this).apply {
            setText(macro.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelectAllOnFocus(true)
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (isNew) "Saved ${macro.steps.size} steps. Name this task" else "Rename task")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    macro.name = name.take(60)
                    MacroStore.upsert(this, macro)
                    refresh()
                }
            }
            .setNegativeButton(if (isNew) "Keep default" else "Cancel", null)
            .show()
        input.requestFocus()
    }

    private fun showSteps(macro: Macro) {
        if (macro.steps.isEmpty()) {
            toast("This task has no steps")
            return
        }
        val labels = macro.steps.mapIndexed { i, step -> "${i + 1}. ${step.label(this)}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("${macro.name} (tap a step to remove it)")
            .setItems(labels) { _, which ->
                MaterialAlertDialogBuilder(this)
                    .setMessage("Remove step ${which + 1}: ${labels[which].substringAfter(". ")}?")
                    .setPositiveButton("Remove") { _, _ ->
                        macro.steps.removeAt(which)
                        MacroStore.upsert(this, macro)
                        refresh()
                        showSteps(macro)
                    }
                    .setNegativeButton("Cancel") { _, _ -> showSteps(macro) }
                    .show()
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun chooseRepeat(macro: Macro) {
        val labels = REPEAT_CHOICES.map { if (it == 1) "Once" else "$it times" }.toTypedArray()
        val selected = REPEAT_CHOICES.indexOf(macro.repeat).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("How many times should it run?")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                macro.repeat = REPEAT_CHOICES[which]
                MacroStore.upsert(this, macro)
                refresh()
                dialog.dismiss()
            }
            .show()
    }

    private fun chooseSpeed(macro: Macro) {
        val labels = Speed.CHOICES.map { speed ->
            when (speed) {
                1 -> "1x (as recorded)"
                Speed.MAX -> "Maximum (as fast as the phone allows)"
                else -> Speed.label(speed)
            }
        }.toTypedArray()
        val selected = Speed.CHOICES.indexOf(macro.speed).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("How fast should the steps run?")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                macro.speed = Speed.CHOICES[which]
                MacroStore.upsert(this, macro)
                refresh()
                dialog.dismiss()
            }
            .show()
    }

    private fun pinShortcut(macro: Macro) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            toast("Your launcher does not support shortcuts")
            return
        }
        val intent = Intent(this, RunActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(RunActivity.EXTRA_MACRO_ID, macro.id)
        val shortcut = ShortcutInfoCompat.Builder(this, macro.id)
            .setShortLabel(macro.name.take(25))
            .setLongLabel("Run ${macro.name}")
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
    }

    private fun confirmDelete(macro: Macro) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete \"${macro.name}\"?")
            .setMessage("This removes the recorded steps. It cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                MacroStore.delete(this, macro.id)
                ShortcutManagerCompat.disableShortcuts(this, listOf(macro.id), "This task was deleted")
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
