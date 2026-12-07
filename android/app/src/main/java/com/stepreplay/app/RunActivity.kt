package com.stepreplay.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Invisible activity launched by Home screen shortcuts to start a task with one tap. */
class RunActivity : Activity() {

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val macro = intent.getStringExtra(EXTRA_MACRO_ID)?.let { MacroStore.get(this, it) }
        val service = MacroService.instance
        when {
            macro == null -> toast("This task no longer exists")
            service == null -> {
                toast("Turn on Replay in Accessibility settings first")
                startActivity(Intent(this, MainActivity::class.java))
            }
            service.mode != MacroService.Mode.IDLE -> toast("Another task is running")
            else -> service.play(macro)
        }
        finish()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
