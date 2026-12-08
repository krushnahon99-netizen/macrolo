package com.stepreplay.app

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class MacroAdapter(
    private val onRun: (Macro) -> Unit,
    private val onMore: (Macro, View) -> Unit,
) : RecyclerView.Adapter<MacroAdapter.Holder>() {

    private var items: List<Macro> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Macro>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.name)
        val meta: TextView = view.findViewById(R.id.meta)
        val run: View = view.findViewById(R.id.run)
        val more: View = view.findViewById(R.id.more)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_macro, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val macro = items[position]
        val context = holder.itemView.context
        val apps = macro.steps
            .filter { it.type == StepType.LAUNCH_APP || it.type == StepType.OPEN_URL }
            .map { appLabel(context, it.pkg) }
            .distinct()
        val parts = mutableListOf("${macro.steps.size} steps")
        if (apps.isNotEmpty()) parts += apps.joinToString(", ")
        if (macro.repeat > 1) parts += "runs ${macro.repeat}x"
        if (macro.speed != 1) parts += "speed ${Speed.label(macro.speed)}"

        holder.name.text = macro.name
        holder.meta.text = parts.joinToString("  ·  ")
        holder.run.contentDescription = "Run ${macro.name}"
        holder.run.setOnClickListener { onRun(macro) }
        holder.more.setOnClickListener { onMore(macro, it) }
    }

    override fun getItemCount() = items.size
}
