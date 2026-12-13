package com.stepreplay.app

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** The steps of a task in the editor: each row shows the pause before the step, the step, and its actions. */
class StepAdapter(
    private val onPause: (Int) -> Unit,
    private val onDelete: (Int) -> Unit,
    private val onMore: (Int, View) -> Unit,
    private val onRandom: (Int) -> Unit,
) : RecyclerView.Adapter<StepAdapter.Holder>() {

    private var steps: List<Step> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Step>) {
        steps = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val pause: TextView = view.findViewById(R.id.pause)
        val number: TextView = view.findViewById(R.id.number)
        val label: TextView = view.findViewById(R.id.label)
        val randomBadge: TextView = view.findViewById(R.id.randomBadge)
        val delete: ImageButton = view.findViewById(R.id.delete)
        val more: ImageButton = view.findViewById(R.id.stepMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_step, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val step = steps[position]
        val context = holder.itemView.context
        val label = step.label(context)
        // A Wait step is itself the pause, so its row has no separate pause line above it.
        if (step.type == StepType.WAIT) {
            holder.pause.visibility = View.GONE
        } else {
            holder.pause.visibility = View.VISIBLE
            holder.pause.text = "Pause ${formatDuration(step.delayMs)}  (tap to change)"
            holder.pause.contentDescription = "Pause before step ${position + 1}: ${formatDuration(step.delayMs)}. Tap to change."
            holder.pause.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(onPause) }
        }
        holder.number.text = "${position + 1}"
        holder.label.text = label
        holder.label.setOnClickListener {
            if (step.type == StepType.WAIT) holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(onPause)
        }
        if (step.random) {
            holder.randomBadge.visibility = View.VISIBLE
            holder.randomBadge.contentDescription =
                "Step ${position + 1} taps a random item of the same kind each run. Tap to change."
            holder.randomBadge.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(onRandom) }
        } else {
            holder.randomBadge.visibility = View.GONE
            holder.randomBadge.setOnClickListener(null)
        }
        holder.delete.contentDescription = "Delete step ${position + 1}: $label"
        holder.delete.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(onDelete) }
        holder.more.contentDescription = "More for step ${position + 1}"
        holder.more.setOnClickListener { v -> holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { onMore(it, v) } }
    }

    override fun getItemCount() = steps.size
}
