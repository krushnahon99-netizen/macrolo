package com.stepreplay.app

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar

/**
 * Edits a task's steps: delete steps, change or trim the pauses between them, reorder them, and record new steps
 * into any point of the task. Changes are kept on a working copy until Save, so going back can discard them.
 */
class EditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
        private val TRIM_CHOICES = longArrayOf(500L, 1000L, 2000L, 3000L, 5000L)
        private const val MAX_PAUSE_MS = 60L * 60L * 1000L
    }

    private lateinit var macroId: String
    private lateinit var task: Macro
    private var dirty = false

    private lateinit var title: TextView
    private lateinit var summary: TextView
    private lateinit var saveButton: MaterialButton
    private lateinit var empty: TextView
    private lateinit var adapter: StepAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)
        title = findViewById(R.id.title)
        summary = findViewById(R.id.summary)
        saveButton = findViewById(R.id.save)
        empty = findViewById(R.id.emptySteps)

        adapter = StepAdapter(
            onPause = ::editPause,
            onDelete = ::deleteStep,
            onMore = ::showStepMenu,
            onRandom = ::toggleRandom,
        )
        findViewById<RecyclerView>(R.id.steps).apply {
            layoutManager = LinearLayoutManager(this@EditorActivity)
            adapter = this@EditorActivity.adapter
        }
        findViewById<View>(R.id.back).setOnClickListener { leave() }
        saveButton.setOnClickListener {
            save()
            toast("Saved")
            finish()
        }
        findViewById<MaterialButton>(R.id.trim).setOnClickListener { chooseTrim() }
        findViewById<MaterialButton>(R.id.recordMore).setOnClickListener { recordAt(task.steps.size) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })

        if (!load(intent.getStringExtra(EXTRA_MACRO_ID))) finish()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Coming back after recording new steps: the saved task now holds them.
        if (!load(intent.getStringExtra(EXTRA_MACRO_ID))) finish()
    }

    private fun load(id: String?): Boolean {
        val stored = id?.let { MacroStore.get(this, it) }
        if (stored == null) {
            toast("This task no longer exists")
            return false
        }
        macroId = stored.id
        task = stored.forEditing()
        dirty = false
        render()
        return true
    }

    private fun render() {
        title.text = task.name
        val total = task.steps.sumOf { it.delayMs }
        summary.text = "${task.steps.size} steps  ·  about ${formatDuration(total)} of pauses" +
            if (dirty) "  ·  unsaved" else ""
        saveButton.isEnabled = dirty
        saveButton.alpha = if (dirty) 1f else 0.5f
        empty.visibility = if (task.steps.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(task.steps.toList())
    }

    private fun changed() {
        dirty = true
        render()
    }

    private fun save() {
        // Keep run settings changed elsewhere (speed from the floating bar, repeat, name) while this was open.
        val stored = MacroStore.get(this, macroId)
        val toSave = task.copy(
            steps = task.steps.toMutableList(),
            name = stored?.name ?: task.name,
            repeat = stored?.repeat ?: task.repeat,
            speed = stored?.speed ?: task.speed,
        )
        MacroStore.upsert(this, toSave)
        dirty = false
    }

    private fun leave() {
        if (!dirty) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Save your changes?")
            .setMessage("You changed the steps of \"${task.name}\".")
            .setPositiveButton("Save") { _, _ ->
                save()
                finish()
            }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Keep editing", null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun deleteStep(index: Int) {
        if (index !in task.steps.indices) return
        val removed = task.steps.removeAt(index)
        changed()
        Snackbar.make(findViewById(R.id.steps), "Step ${index + 1} deleted", Snackbar.LENGTH_LONG)
            .setAction("Undo") {
                task.steps.add(index.coerceAtMost(task.steps.size), removed)
                changed()
            }
            .show()
    }

    private fun showStepMenu(index: Int, anchor: View) {
        val step = task.steps.getOrNull(index) ?: return
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, if (step.type == StepType.WAIT) "Change wait time" else "Change pause before")
            if (step.random) menu.add(0, 7, 1, "Tap the recorded item each run")
            else if (step.canPickRandom) menu.add(0, 7, 1, "Tap a random item each run")
            menu.add(0, 2, 2, "Record new steps before this")
            menu.add(0, 3, 3, "Record new steps after this")
            if (index > 0) menu.add(0, 4, 4, "Move up")
            if (index < task.steps.lastIndex) menu.add(0, 5, 5, "Move down")
            menu.add(0, 6, 6, "Delete")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> editPause(index)
                    2 -> recordAt(index)
                    3 -> recordAt(index + 1)
                    4 -> move(index, index - 1)
                    5 -> move(index, index + 1)
                    6 -> deleteStep(index)
                    7 -> toggleRandom(index)
                }
                true
            }
        }.show()
    }

    /**
     * Switches a tap between the item tapped while recording and a random item of the same kind from the same list,
     * like another video in a feed. Turning it on explains what the run will do first.
     */
    private fun toggleRandom(index: Int) {
        val step = task.steps.getOrNull(index) ?: return
        if (step.random) {
            task.steps[index] = step.copy(random = false)
            changed()
            toast("Step ${index + 1} taps the recorded item again")
            return
        }
        if (!step.canPickRandom) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Tap a random item each run?")
            .setMessage(
                "When the task runs, Replay scrolls as far as you did, then taps a different item of the same kind " +
                    "from that list (another video, product or result) instead of the one you tapped. It avoids the " +
                    "items it picked in the last few runs.\n\n" +
                    "If no other item like it is showing, it taps the one you tapped.\n\n" +
                    "Steps after this one that look for words from the item you tapped (like its title) won't find " +
                    "them on a different item, so delete those or set them to random too.",
            )
            .setPositiveButton("Turn on") { _, _ ->
                val current = task.steps.getOrNull(index) ?: return@setPositiveButton
                task.steps[index] = current.copy(random = true)
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun move(from: Int, to: Int) {
        if (from !in task.steps.indices || to !in task.steps.indices) return
        task.steps.add(to, task.steps.removeAt(from))
        changed()
    }

    private fun editPause(index: Int) {
        val step = task.steps.getOrNull(index) ?: return
        val isWait = step.type == StepType.WAIT
        val input = EditText(this).apply {
            setText("%.1f".format(java.util.Locale.US, step.delayMs / 1000.0))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSelectAllOnFocus(true)
            hint = "Seconds"
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (isWait) "Wait time (seconds)" else "Pause before step ${index + 1} (seconds)")
            .setMessage(
                if (isWait) "A Wait always lasts this long, at any speed."
                else "How long Replay waits before this step at 1x. Faster speeds shorten it.",
            )
            .setView(container)
            .setPositiveButton("Set") { _, _ ->
                val seconds = input.text.toString().replace(',', '.').toDoubleOrNull()
                if (seconds == null || seconds < 0) {
                    toast("Enter a number of seconds, like 1.5")
                    return@setPositiveButton
                }
                val ms = (seconds * 1000).toLong().coerceAtMost(MAX_PAUSE_MS)
                if (isWait && ms == 0L) {
                    task.steps.removeAt(index)
                    toast("Wait removed")
                } else {
                    task.steps[index] = step.copy(delayMs = ms)
                }
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    /** Shortens every recorded pause longer than the chosen limit. Wait steps added on purpose stay as they are. */
    private fun chooseTrim() {
        val labels = TRIM_CHOICES.map { limit ->
            val saved = task.steps.filter { it.type != StepType.WAIT }.sumOf { (it.delayMs - limit).coerceAtLeast(0L) }
            "At most ${formatDuration(limit)} between steps" + if (saved > 0) "  (saves ${formatDuration(saved)})" else ""
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Trim idle time")
            .setItems(labels) { _, which ->
                val limit = TRIM_CHOICES[which]
                var trimmed = 0
                for (i in task.steps.indices) {
                    val step = task.steps[i]
                    if (step.type != StepType.WAIT && step.delayMs > limit) {
                        task.steps[i] = step.copy(delayMs = limit)
                        trimmed++
                    }
                }
                if (trimmed == 0) toast("No pauses were longer than ${formatDuration(limit)}")
                else {
                    toast("Shortened $trimmed pause(s)")
                    changed()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Records new steps that go in before the step at [at] (or at the end). */
    private fun recordAt(at: Int) {
        val service = MacroService.instance
        when {
            service == null -> {
                toast("Turn on Replay in Accessibility settings first")
                return
            }
            service.mode != MacroService.Mode.IDLE -> {
                toast("Another task is running")
                return
            }
        }
        val where = when (at) {
            0 -> "at the start. Recording begins on the Home screen."
            task.steps.size -> "at the end. All ${task.steps.size} steps play first, then recording begins."
            else -> "after step $at. Steps 1 to $at play first, then recording begins."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Record new steps")
            .setMessage(
                "New steps go $where\n\nTap Stop on the floating bar when you are done." +
                    if (dirty) "\n\nYour changes so far will be saved first." else "",
            )
            .setPositiveButton("Start") { _, _ ->
                if (dirty) save()
                val stored = MacroStore.get(this, macroId)?.forEditing() ?: return@setPositiveButton
                MacroService.instance?.recordInto(stored, at)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
