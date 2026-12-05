package org.fossify.commons.dialogs

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.adapters.RenameAdapter
import org.fossify.commons.databinding.DialogRenameBinding
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.AzuRenameHooks
import org.fossify.commons.helpers.RENAME_PATTERN
import org.fossify.commons.helpers.RENAME_SIMPLE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.interfaces.AzuRenamePreview
import org.fossify.commons.views.MyViewPager

class RenameDialog(val activity: BaseSimpleActivity, val paths: ArrayList<String>, val useMediaFileExtension: Boolean, val callback: () -> Unit) {
    var dialog: AlertDialog? = null
    val view = DialogRenameBinding.inflate(LayoutInflater.from(activity), null, false)
    var tabsAdapter: RenameAdapter
    var viewPager: MyViewPager

    // Azu 相簿：預覽每次輸入改了等一下再算（算的時候要讀每張的拍攝時間），只顯示最新那次的結果
    private val azuHandler = Handler(Looper.getMainLooper())
    private var azuGeneration = 0
    private val azuRefresh = Runnable { azuUpdatePreview() }

    init {
        view.apply {
            viewPager = dialogTabViewPager
            tabsAdapter = RenameAdapter(activity, paths)
            tabsAdapter.azuOnChanged = { azuSchedulePreview() }
            viewPager.adapter = tabsAdapter
            viewPager.onPageChangeListener {
                dialogTabLayout.getTabAt(it)!!.select()
                azuOnPage(it)
            }
            viewPager.currentItem = activity.baseConfig.lastRenameUsed

            if (activity.isDynamicTheme()) {
                dialogTabLayout.setBackgroundColor(activity.resources.getColor(R.color.you_dialog_background_color))
            } else {
                dialogTabLayout.setBackgroundColor(root.context.getProperBackgroundColor())
            }

            val textColor = root.context.getProperTextColor()
            dialogTabLayout.setTabTextColors(textColor, textColor)
            dialogTabLayout.setSelectedTabIndicatorColor(root.context.getProperPrimaryColor())

            if (activity.isDynamicTheme()) {
                dialogTabLayout.setBackgroundColor(activity.resources.getColor(R.color.you_dialog_background_color))
            }

            dialogTabLayout.onTabSelectionChanged(tabSelectedAction = {
                viewPager.currentItem = when {
                    it.text.toString().equals(root.context.resources.getString(R.string.simple_renaming), true) -> RENAME_SIMPLE
                    else -> RENAME_PATTERN
                }
            })

            azuSetupFields()
            root.context.updateTextColors(dialogHolder)
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel) { _, _ -> dismissDialog() }
            .apply {
                activity.setupDialogStuff(view.root, this) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                    alertDialog.setOnDismissListener { azuHandler.removeCallbacks(azuRefresh) }
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        tabsAdapter.dialogConfirmed(useMediaFileExtension, viewPager.currentItem) {
                            dismissDialog()
                            if (it) {
                                activity.baseConfig.lastRenameUsed = viewPager.currentItem
                                callback()
                            }
                        }
                    }
                    azuOnPage(viewPager.currentItem)
                }
            }
    }

    private fun dismissDialog() {
        dialog?.dismiss()
    }

    private fun azuOnPage(position: Int) {
        view.renameAzuFieldsScroll.visibility = if (position == RENAME_PATTERN) View.VISIBLE else View.GONE
        azuSchedulePreview(0)
    }

    /** 「格式」分頁下面一排按鈕，點了就把代號插到游標的位置，不用背 % 代號 */
    private fun azuSetupFields() {
        val fields = arrayListOf(
            R.string.azu_rename_field_date to "%Y%M%D_%h%m%s",
            R.string.azu_rename_field_name to "%n",
            R.string.azu_rename_field_number to "%i",
            R.string.azu_rename_field_folder to "%f",
            R.string.azu_rename_field_size to "%x",
        )
        if (AzuRenameHooks.tagsOf != null) fields.add(R.string.azu_rename_field_tags to "%t")

        val ctx = view.root.context
        val primary = ctx.getProperPrimaryColor()
        val density = ctx.resources.displayMetrics.density
        fields.forEach { (label, token) ->
            val chip = TextView(ctx).apply {
                text = ctx.getString(label)
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.normal_text_size))
                val h = (14 * density).toInt()
                val v = (8 * density).toInt()
                setPadding(h, v, h, v)
                background = GradientDrawable().apply {
                    cornerRadius = 18 * density
                    setStroke((1 * density).toInt().coerceAtLeast(1), primary)
                }
                contentDescription = ctx.getString(R.string.azu_rename_insert_field, text)
                setOnClickListener {
                    tabsAdapter.azuTab(RENAME_PATTERN)?.azuInsert(token)
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = (8 * density).toInt()
            view.renameAzuFields.addView(chip, lp)
        }
    }

    private fun azuSchedulePreview(delay: Long = 250) {
        azuHandler.removeCallbacks(azuRefresh)
        azuHandler.postDelayed(azuRefresh, delay)
    }

    private fun azuUpdatePreview() {
        val task = tabsAdapter.azuTab(viewPager.currentItem)?.azuPreviewTask(useMediaFileExtension, AZU_PREVIEW_LIMIT) ?: return
        val generation = ++azuGeneration
        ensureBackgroundThread {
            val preview = try {
                task()
            } catch (e: Exception) {
                null
            }
            activity.runOnUiThread {
                if (generation == azuGeneration && preview != null && dialog?.isShowing != false) {
                    azuShowPreview(preview)
                }
            }
        }
    }

    private fun azuShowPreview(preview: AzuRenamePreview) {
        val ctx = view.root.context
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = preview.error == null
            // 主題的按鈕顏色不會自己變淡，按不了的時候要看得出來
            alpha = if (isEnabled) 1f else 0.38f
        }
        val out = SpannableStringBuilder()
        if (preview.error != null) {
            out.append(ctx.getString(preview.error))
            out.setSpan(ForegroundColorSpan(0xFFE53935.toInt()), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val primary = ctx.getProperPrimaryColor()
            preview.rows.forEachIndexed { index, row ->
                if (index > 0) out.append("\n\n")
                out.append(row.oldName).append("\n→ ")
                val start = out.length
                out.append(row.newName ?: ctx.getString(row.note ?: R.string.azu_rename_same))
                out.setSpan(
                    ForegroundColorSpan(if (row.newName != null) primary else ctx.getProperTextColor().adjustAlpha(0.6f)),
                    start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val more = preview.total - preview.rows.size
            if (more > 0) out.append("\n\n").append(ctx.getString(R.string.azu_rename_more, more))
            // 格式裡有不認得的 % 代號（例如打錯的 %q）：提醒一下，不擋
            if (preview.unknownCodes.isNotEmpty()) {
                out.append("\n\n")
                val warnStart = out.length
                out.append(ctx.getString(R.string.azu_rename_unknown_codes, preview.unknownCodes.joinToString("、")))
                out.setSpan(ForegroundColorSpan(0xFFF57C00.toInt()), warnStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        view.renameAzuPreview.text = out
    }

    private companion object {
        const val AZU_PREVIEW_LIMIT = 20
    }
}
