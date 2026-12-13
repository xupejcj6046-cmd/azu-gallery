package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.helpers.SORT_BY_DATE_MODIFIED
import org.fossify.commons.helpers.SORT_BY_DATE_TAKEN
import org.fossify.commons.helpers.SORT_DESCENDING
import org.fossify.gallery.helpers.GROUP_BY_DATE_TAKEN_DAILY
import org.fossify.gallery.helpers.GROUP_BY_DATE_TAKEN_MONTHLY
import org.fossify.gallery.helpers.GROUP_BY_LAST_MODIFIED_DAILY
import org.fossify.gallery.helpers.GROUP_BY_LAST_MODIFIED_MONTHLY
import org.fossify.gallery.helpers.GROUP_BY_NONE
import org.fossify.gallery.helpers.GROUP_DESCENDING
import org.fossify.gallery.helpers.GROUP_SHOW_FILE_COUNT
import java.util.Locale

/**
 * azu24：排序跟日期分組一起看（測試者回饋「換排序好像沒反應」）。
 *
 * Fossify 原本排序和分組是兩個獨立設定：照日期分組時，組的先後只看分組設定，排序只在同一組裡面排。
 * 「全部照片」第一次打開就預設照拍照日期每日分組、新的在上，所以在那裡改「拍照日期遞增」組還是新的在上，
 * 改「名稱／大小」也只在每一天裡面換順序（每天只有幾張，看起來都沒變）。
 *
 * 現在：照日期分組時
 * - 選日期排序（拍照日期、最後修改）：組的先後跟著排序的遞增／遞減走。
 * - 選其他排序（名稱、路徑、大小、隨機）：先改成不分組，結果才看得出來；原本的分組記下來，
 *   之後改回日期排序時自動恢復（方向照新的排序）。
 * 照檔案類型、副檔名、資料夾分組時，組裡的排序本來就看得出來，不動。
 */
object AzuSortGrouping {
    enum class Change { NONE, DIRECTION, TURNED_OFF, RESTORED }

    data class Result(val grouping: Int, val saved: Int?, val change: Change)

    private const val DATE_GROUPS = GROUP_BY_LAST_MODIFIED_DAILY or GROUP_BY_LAST_MODIFIED_MONTHLY or
        GROUP_BY_DATE_TAKEN_DAILY or GROUP_BY_DATE_TAKEN_MONTHLY

    private fun isDateGrouping(grouping: Int) = grouping and GROUP_BY_NONE == 0 && grouping and DATE_GROUPS != 0

    private fun isDateSorting(sorting: Int) = sorting and (SORT_BY_DATE_TAKEN or SORT_BY_DATE_MODIFIED) != 0

    private fun withDirection(grouping: Int, sorting: Int) = if (sorting and SORT_DESCENDING != 0) {
        grouping or GROUP_DESCENDING
    } else {
        grouping and GROUP_DESCENDING.inv()
    }

    /**
     * @param sorting 新選的排序
     * @param grouping 這個畫面現在的分組
     * @param saved 之前因為排序而關掉的日期分組（沒有就是 null）
     */
    fun plan(sorting: Int, grouping: Int, saved: Int?): Result {
        if (isDateGrouping(grouping)) {
            if (isDateSorting(sorting)) {
                val g = withDirection(grouping, sorting)
                return Result(g, null, if (g == grouping) Change.NONE else Change.DIRECTION)
            }
            val off = GROUP_BY_NONE or (grouping and (GROUP_DESCENDING or GROUP_SHOW_FILE_COUNT))
            return Result(off, grouping, Change.TURNED_OFF)
        }

        if (grouping and GROUP_BY_NONE != 0 && saved != null && isDateGrouping(saved)) {
            return if (isDateSorting(sorting)) {
                Result(withDirection(saved, sorting), null, Change.RESTORED)
            } else {
                Result(grouping, saved, Change.NONE)
            }
        }

        // 使用者自己改過分組（不是「不分組」了），之前記的就不要了
        return Result(grouping, null, Change.NONE)
    }

    /**
     * 選了排序之後要一起調整哪些分組（"" 是共用的）。跟排序存的位置一致：
     * 「只用在這個資料夾」→ 這個資料夾的；套用到全部 → 共用的，這個資料夾自己有分組的話也要改（畫面看的是它），放最後。
     */
    fun scopes(useForThisFolder: Boolean, hasCustomGrouping: Boolean, path: String): List<String> = when {
        useForThisFolder -> listOf(path)
        hasCustomGrouping && path.isNotEmpty() -> listOf("", path)
        else -> listOf("")
    }

    /** 「最近編輯」一律照編輯時間排，不給排序鈕（選了也不會變，還會改到全部資料夾的排序） */
    fun canSort(path: String) = path != AzuVirtualFolders.RECENT_EDITS

    // ---- 記住被關掉的分組（存在 azu_settings，跟原本的設定分開） ----
    private const val FILE = "azu_settings"
    private const val SAVED_PREFIX = "sort_grouping_saved_"

    private fun key(scope: String) = SAVED_PREFIX + scope.lowercase(Locale.ROOT)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** @param scope 資料夾路徑（那個資料夾自己的分組），空字串是共用的分組 */
    fun saved(context: Context, scope: String): Int? {
        val p = prefs(context)
        return if (p.contains(key(scope))) p.getInt(key(scope), 0) else null
    }

    fun setSaved(context: Context, scope: String, value: Int?) {
        val e = prefs(context).edit()
        if (value == null) e.remove(key(scope)) else e.putInt(key(scope), value)
        e.apply()
    }
}
