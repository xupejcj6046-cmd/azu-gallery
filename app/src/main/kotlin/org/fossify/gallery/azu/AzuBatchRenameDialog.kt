package org.fossify.gallery.azu

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.onTextChangeListener
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.views.MyAppCompatCheckbox
import org.fossify.commons.views.MyCompatRadioButton
import org.fossify.commons.views.MyEditText
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import java.io.File

/**
 * Azu 相簿 azu23：批次改名（多選照片、多選資料夾都用這個）。
 * 方式可以疊加：尋找取代 → 前後加字 → 流水號；下面即時列出「舊名 → 新名」，有任何一列有問題就不能按「改名」。
 * 規則在 [AzuRenamePlan]，真的改名在 [AzuBatchRename]。
 * @param onPattern 照片才有：切到原本的「格式」改名（日期、%i 那些代號）
 */
class AzuBatchRenameDialog(
    private val activity: BaseSimpleActivity,
    private val items: List<AzuRenamePlan.Item>,
    private val isFolders: Boolean,
    private val onPattern: (() -> Unit)?,
    private val onDone: () -> Unit,
) {
    companion object {
        private const val PREVIEW_LIMIT = 300
        /** 點子 12/25 B2：記住上次的規則（檔案、資料夾分開記） */
        private const val PREFS = "azu_batch_rename"
    }

    private val ctx = activity
    private val density = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var dialog: AlertDialog? = null
    private var rows: List<AzuRenamePlan.Row> = emptyList()

    /** 每個資料夾裡現有的名字（小寫），開對話框時列一次，之後判斷撞名不用再去看檔案 */
    @Volatile
    private var listing: Map<String, Set<String>>? = null

    private val prefix = edit(R.string.azu_brn_prefix)
    private val suffix = edit(R.string.azu_brn_suffix)
    private val find = edit(R.string.azu_brn_find)
    private val replace = edit(R.string.azu_brn_replace)
    private val ignoreCase = check(R.string.azu_brn_ignore_case)
    private val numbering = check(R.string.azu_brn_numbering)
    private val pattern = edit(R.string.azu_brn_pattern).apply { setText("*_###") }
    private val start = edit(R.string.azu_brn_start).apply {
        setText("1")
        inputType = InputType.TYPE_CLASS_NUMBER
    }
    private val orderName = radio(R.string.azu_brn_order_name)
    private val orderTaken = radio(R.string.azu_brn_order_taken)
    private val orderModified = radio(R.string.azu_brn_order_modified)
    private val orderGroup = RadioGroup(ctx).apply {
        orientation = RadioGroup.VERTICAL
        addView(orderName)
        if (!isFolders) addView(orderTaken)
        addView(orderModified)
        check(orderName.id)
    }
    private val descending = check(R.string.azu_brn_descending)
    private val numberingBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(pattern)
        addView(hint(R.string.azu_brn_pattern_hint))
        addView(start)
        addView(label(R.string.azu_brn_order))
        addView(orderGroup)
        addView(descending)
    }
    private val summary = MyTextView(ctx).apply { textSize = 14f }
    private val preview = MyTextView(ctx).apply {
        textSize = 13f
        setLineSpacing(0f, 1.15f)
    }

    private fun dp(value: Int) = (value * density).toInt()

    private fun edit(hintId: Int) = MyEditText(ctx).apply {
        hint = ctx.getString(hintId)
        isSingleLine = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun check(textId: Int) = MyAppCompatCheckbox(ctx).apply { text = ctx.getString(textId) }

    private fun radio(textId: Int) = MyCompatRadioButton(ctx).apply {
        id = View.generateViewId()
        text = ctx.getString(textId)
    }

    private fun label(textId: Int) = MyTextView(ctx).apply {
        text = ctx.getString(textId)
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun hint(textId: Int) = MyTextView(ctx).apply {
        text = ctx.getString(textId)
        textSize = 12f
        alpha = 0.7f
    }

    init {
        val clear = MyTextView(ctx).apply {
            text = ctx.getString(R.string.azu_brn_clear)
            setTextColor(ctx.getProperPrimaryColor())
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { applyOptions(AzuRenamePlan.Options()) }
        }
        // 12/30 走查：「用格式改名」原本是對話框的第三顆按鈕；窄的手機（realme 360dp 寬）三顆排不下，
        // 按鈕列改成上下疊，按鈕列本身高度又被限制，「取消」被切掉、「用格式改名」整個看不到。
        // 改成放在內容最上面的連結（跟「全部清空」同一種樣子），按鈕列只留「改名」「取消」兩顆，窄螢幕也排得下
        val usePattern = onPattern?.let { open ->
            MyTextView(ctx).apply {
                text = ctx.getString(R.string.azu_brn_use_pattern)
                setTextColor(ctx.getProperPrimaryColor())
                textSize = 14f
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener {
                    dialog?.dismiss()
                    open()
                }
            }
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(clear)
            if (usePattern != null) addView(usePattern)
            addView(label(R.string.azu_brn_section_find))
            addView(find)
            addView(replace)
            addView(hint(R.string.azu_brn_replace_hint))
            addView(ignoreCase)
            addView(label(R.string.azu_brn_section_add))
            addView(prefix)
            addView(suffix)
            addView(label(R.string.azu_brn_section_number))
            addView(numbering)
            addView(numberingBox)
            addView(label(R.string.azu_brn_section_preview))
            addView(summary)
            addView(preview)
        }
        listOf(prefix, suffix, find, replace, pattern, start).forEach { it.onTextChangeListener { schedule() } }
        listOf(ignoreCase, descending).forEach { it.setOnCheckedChangeListener { _, _ -> schedule() } }
        numbering.setOnCheckedChangeListener { _, checked ->
            numberingBox.visibility = if (checked) View.VISIBLE else View.GONE
            schedule()
        }
        orderGroup.setOnCheckedChangeListener { _, _ -> schedule() }
        applyOptions(loadOptions())

        val builder = ctx.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_brn_run, null)
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
        // 捲動區上下留一點空、捲動時上下緣出現分隔線：往下捲時欄位才不會貼著標題被切一半（看起來像疊到標題上）
        val scroll = ScrollView(ctx).apply {
            setPadding(0, dp(8), 0, dp(4))
            clipToPadding = true
            scrollIndicators = View.SCROLL_INDICATOR_TOP or View.SCROLL_INDICATOR_BOTTOM
            addView(column)
        }
        builder.apply {
            ctx.setupDialogStuff(scroll, this,
                titleText = ctx.getString(if (isFolders) R.string.azu_brn_title_folders else R.string.azu_brn_title_files, items.size)) { alert ->
                dialog = alert
                alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { run() }
                alert.setOnDismissListener { handler.removeCallbacksAndMessages(null) }
                setRunEnabled(false)
                ensureBackgroundThread {
                    listing = items.map { it.parent }.distinct().associateWith { dir ->
                        File(dir).list()?.mapTo(HashSet()) { it.lowercase() } ?: emptySet()
                    }
                    activity.runOnUiThread { schedule(0) }
                }
            }
        }
    }

    private fun prefsKey(name: String) = (if (isFolders) "folders_" else "files_") + name

    private fun loadOptions(): AzuRenamePlan.Options {
        val prefs = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val saved = prefs.all.filterKeys { it.startsWith(prefsKey("")) }
            .map { (key, value) -> key.removePrefix(prefsKey("")) to value?.toString() }.toMap()
        return AzuRememberedOptions.renameFromMap(saved, isFolders)
    }

    private fun saveOptions(options: AzuRenamePlan.Options) {
        val editor = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
        AzuRememberedOptions.renameToMap(options).forEach { (key, value) -> editor.putString(prefsKey(key), value) }
        editor.apply()
    }

    /** 把選項填回畫面（打開時填上次的；按「清空」填預設） */
    private fun applyOptions(o: AzuRenamePlan.Options) {
        prefix.setText(o.prefix)
        suffix.setText(o.suffix)
        find.setText(o.find)
        replace.setText(o.replace)
        ignoreCase.isChecked = o.ignoreCase
        numbering.isChecked = o.numbering
        numberingBox.visibility = if (o.numbering) View.VISIBLE else View.GONE
        pattern.setText(o.pattern)
        start.setText(o.start.toString())
        orderGroup.check(
            when (o.order) {
                AzuRenamePlan.Order.TAKEN -> if (isFolders) orderName.id else orderTaken.id
                AzuRenamePlan.Order.MODIFIED -> orderModified.id
                AzuRenamePlan.Order.NAME -> orderName.id
            }
        )
        descending.isChecked = o.descending
        schedule()
    }

    private fun options() = AzuRenamePlan.Options(
        prefix = prefix.text.toString(),
        suffix = suffix.text.toString(),
        find = find.text.toString(),
        replace = replace.text.toString(),
        ignoreCase = ignoreCase.isChecked,
        numbering = numbering.isChecked,
        pattern = pattern.text.toString(),
        start = start.text.toString().toIntOrNull()?.coerceIn(0, 999_999_999) ?: 1,
        order = when (orderGroup.checkedRadioButtonId) {
            orderTaken.id -> AzuRenamePlan.Order.TAKEN
            orderModified.id -> AzuRenamePlan.Order.MODIFIED
            else -> AzuRenamePlan.Order.NAME
        },
        descending = descending.isChecked,
    )

    private fun setRunEnabled(enabled: Boolean) {
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.38f
        }
    }

    private fun schedule(delay: Long = 250) {
        // 改了任何設定，在新的預覽算好之前都不能按「改名」（不然會照舊的預覽改）
        setRunEnabled(false)
        generation++
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ compute() }, delay)
    }

    private fun compute() {
        val names = listing ?: return
        val options = options()
        val current = ++generation
        setRunEnabled(false)
        ensureBackgroundThread {
            val result = AzuRenamePlan.plan(items, options) { path ->
                val dir = path.substringBeforeLast('/', "")
                val set = names[dir]
                if (set != null) path.substringAfterLast('/').lowercase() in set else File(path).exists()
            }
            activity.runOnUiThread {
                if (current != generation || dialog?.isShowing != true) return@runOnUiThread
                rows = result
                show(result)
            }
        }
    }

    private fun reason(problem: AzuRenamePlan.Problem) = ctx.getString(
        when (problem) {
            AzuRenamePlan.Problem.TAKEN -> R.string.azu_brn_problem_taken
            AzuRenamePlan.Problem.DUPLICATE -> R.string.azu_brn_problem_duplicate
            AzuRenamePlan.Problem.BAD_CHARS -> R.string.azu_brn_problem_chars
            AzuRenamePlan.Problem.EMPTY -> R.string.azu_brn_problem_empty
            AzuRenamePlan.Problem.TOO_LONG -> R.string.azu_brn_problem_long
            AzuRenamePlan.Problem.HIDDEN -> R.string.azu_brn_problem_hidden
        }
    )

    private fun show(rows: List<AzuRenamePlan.Row>) {
        val changed = rows.count { it.changed }
        val problems = rows.count { it.problem != null }
        summary.text = when {
            problems > 0 -> ctx.getString(R.string.azu_brn_summary_problems, changed, problems)
            changed == 0 -> ctx.getString(R.string.azu_brn_summary_nothing)
            else -> ctx.getString(R.string.azu_brn_summary_ok, changed)
        }
        summary.setTextColor(if (problems > 0) 0xFFE53935.toInt() else ctx.getProperTextColor())
        // 有問題的排最前面，使用者才看得到
        val shown = (rows.filter { it.problem != null } + rows.filter { it.problem == null }).take(PREVIEW_LIMIT)
        val out = SpannableStringBuilder()
        val gray = (ctx.getProperTextColor() and 0x00FFFFFF) or 0x88000000.toInt()
        val primary = ctx.getProperPrimaryColor()
        shown.forEach { row ->
            val start = out.length
            out.append(row.oldName)
            if (row.changed) {
                out.append("  →  ")
                val nameStart = out.length
                out.append(row.newName)
                if (row.problem == null) out.setSpan(ForegroundColorSpan(primary), nameStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            row.problem?.let {
                out.append("（").append(reason(it)).append("）")
                out.setSpan(ForegroundColorSpan(0xFFE53935.toInt()), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (!row.changed && row.problem == null) out.setSpan(ForegroundColorSpan(gray), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append('\n')
        }
        if (rows.size > shown.size) out.append(ctx.getString(R.string.azu_brn_more, rows.size - shown.size))
        preview.text = out
        setRunEnabled(AzuRenamePlan.canRun(rows))
    }

    private fun run() {
        val current = rows
        if (!AzuRenamePlan.canRun(current)) return
        saveOptions(options())
        dialog?.dismiss()
        AzuBatchRename.run(activity, current, isFolders, onDone)
    }
}
