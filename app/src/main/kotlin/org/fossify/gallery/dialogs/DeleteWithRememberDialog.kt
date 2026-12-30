package org.fossify.gallery.dialogs

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.gallery.databinding.DialogDeleteWithRememberBinding

class DeleteWithRememberDialog(
    private val activity: Activity,
    private val message: String,
    private val showSkipRecycleBinOption: Boolean,
    // 12/30 走查：勾「略過回收桶」之後的問句（永久刪除、救不回來）；null＝不換
    private val skipMessage: String? = null,
    private val callback: (remember: Boolean, skipRecycleBin: Boolean) -> Unit
) {
    companion object {
        /** 對話框上要顯示的問句：勾了略過回收桶、又有永久刪除的說法，就換成那一句 */
        fun messageFor(message: String, skipMessage: String?, skipChecked: Boolean): String =
            if (skipChecked && skipMessage != null) skipMessage else message
    }

    private var dialog: AlertDialog? = null
    private val binding = DialogDeleteWithRememberBinding.inflate(activity.layoutInflater)

    init {
        binding.deleteRememberTitle.text = message
        binding.skipTheRecycleBinCheckbox.beGoneIf(!showSkipRecycleBinOption)
        // 原本勾了略過回收桶，問句還是「移到回收桶嗎」；勾、取消勾時跟著換
        binding.skipTheRecycleBinCheckbox.setOnCheckedChangeListener { _, checked ->
            binding.deleteRememberTitle.text = messageFor(message, skipMessage, checked)
        }
        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.yes) { dialog, which -> dialogConfirmed() }
            .setNegativeButton(org.fossify.commons.R.string.no, null)
            .apply {
                activity.setupDialogStuff(binding.root, this) { alertDialog ->
                    dialog = alertDialog
                }
            }
    }

    private fun dialogConfirmed() {
        dialog?.dismiss()
        callback(binding.deleteRememberCheckbox.isChecked, binding.skipTheRecycleBinCheckbox.isChecked)
    }
}
