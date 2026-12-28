package com.ringdroid.dialog

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** Local, copyable timing report for diagnostic builds; never sends data anywhere. */
internal class LoadReportDialog(context: Context, report: String) {
    private val text = "${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n$report"
    private val dialog =
        AlertDialog.Builder(context)
            .setTitle("Loading timings (diagnostic)")
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(android.R.string.copy) { _, _ ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Loading timings", text))
            }.create()

    fun show() {
        dialog.show()
    }

    fun dismiss() {
        dialog.dismiss()
    }
}
