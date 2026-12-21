package com.rootfiles.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.setPadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.rootfiles.app.R
import com.rootfiles.app.theme.NO_LIGATURES
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import java.io.IOException
import java.util.concurrent.Executors

private val workers = Executors.newCachedThreadPool()
private val mainThread = Handler(Looper.getMainLooper())

/** Runs [work] off the screen thread and hands the result back on it. */
fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
    workers.execute {
        val result = try {
            Result.success(work())
        } catch (e: IOException) {
            Result.failure(e)
        } catch (e: RuntimeException) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            Result.failure(IOException("Not enough memory"))
        }
        mainThread.post { done(result) }
    }
}

fun Context.toast(text: String, long: Boolean = false) =
    Toast.makeText(applicationContext, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", text))
    toast("Copied to clipboard")
}

object Dialogs {
    fun builder(context: Context): MaterialAlertDialogBuilder {
        val bg = ContextCompat.getDrawable(context, R.drawable.bg_dialog)
        return MaterialAlertDialogBuilder(context).apply {
            if (bg != null) {
                setBackground(android.graphics.drawable.InsetDrawable(bg, context.dp(16), context.dp(16), context.dp(16), context.dp(16)))
            }
        }
    }

    fun message(context: Context, title: String, text: String) {
        builder(context).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    fun confirm(context: Context, title: String, text: String, yes: String = "Yes", onYes: () -> Unit) {
        builder(context).setTitle(title).setMessage(text)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A text field inside a themed outline box, with dialog side margins. */
    fun field(context: Context, hint: String, value: String = "", password: Boolean = false): Pair<View, TextInputEditText> {
        val layout = TextInputLayout(context)
        layout.hint = hint
        val edit = TextInputEditText(layout.context)
        edit.setText(value)
        edit.inputType = InputType.TYPE_CLASS_TEXT or
            if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (password) layout.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        layout.addView(edit)
        val frame = FrameLayout(context)
        frame.setPadding(context.dp(24), context.dp(8), context.dp(24), 0)
        frame.addView(layout)
        return frame to edit
    }

    fun column(context: Context, vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it) }
    }

    fun input(
        context: Context,
        title: String,
        hint: String,
        value: String = "",
        ok: String = "OK",
        password: Boolean = false,
        onOk: (String) -> Unit,
    ) {
        val (view, edit) = field(context, hint, value, password)
        val dialog = builder(context).setTitle(title).setView(view)
            .setPositiveButton(ok) { _, _ -> onOk(edit.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
        showWithKeyboard(dialog, edit)
        val dot = value.lastIndexOf('.')
        edit.setSelection(0, if (dot > 0) dot else value.length)
    }

    fun showWithKeyboard(dialog: AlertDialog, edit: View) {
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        edit.requestFocus()
    }

    data class Choice(val label: String, val icon: Int = 0, val run: () -> Unit)

    fun choose(context: Context, title: String, choices: List<Choice>) {
        val tint = context.themeColor(com.google.android.material.R.attr.colorControlNormal)
        val adapter = object : ArrayAdapter<Choice>(context, R.layout.item_choice, choices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_choice, parent, false)) as TextView
                val choice = choices[position]
                row.text = choice.label
                val icon = if (choice.icon == 0) null else ContextCompat.getDrawable(context, choice.icon)?.mutate()
                icon?.setTint(tint)
                icon?.setBounds(0, 0, context.dp(28), context.dp(28))
                row.setCompoundDrawablesRelative(icon, null, null, null)
                return row
            }
        }
        builder(context).setTitle(title).setAdapter(adapter) { _, which -> choices[which].run() }.show()
    }

    /** A label/value table; tapping a value copies it. */
    fun table(context: Context, rows: List<Pair<String, String>>): Pair<LinearLayout, Map<String, TextView>> {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(24))
        }
        val values = LinkedHashMap<String, TextView>()
        for ((label, value) in rows) {
            val row = LinearLayout(context)
            val name = TextView(context).apply {
                text = "$label:"
                textSize = 14f
            }
            val text = TextView(context).apply {
                fontFeatureSettings = NO_LIGATURES
                this.text = value
                textSize = 14f
                setTextColor(context.themeColor(android.R.attr.textColorPrimary))
                setOnClickListener { context.copyText(this.text.toString()) }
            }
            row.addView(name, LinearLayout.LayoutParams(context.dp(108), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setPadding(0, context.dp(2), 0, context.dp(2))
            box.addView(row)
            values[label] = text
        }
        return box to values
    }
}
