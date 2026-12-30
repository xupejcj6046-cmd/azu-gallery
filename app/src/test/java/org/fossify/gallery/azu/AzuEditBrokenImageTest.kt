package org.fossify.gallery.azu

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 4 項：壞掉的圖片按編輯
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuEditBrokenImageTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
    private fun res(rel: String) = File(main, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun item4_brokenImage_explainsAndClosesTheEditor() {
        val edit = code("activities/EditActivity.kt")
        val failed = edit.substringAfter("private fun loadDefaultImageView()").substringBefore("override fun onResourceReady(")
        // 原本只處理「暫存圖讀不到改讀原圖」，原圖也讀不到就留一片空白
        assertTrue(failed.contains("} else if (!azuFirstLoadDone) {"))
        // 12/30 審查：不再第一次失敗就關，交給 AzuEditLoad 判斷（行為測試在 AzuEditLoadTest）
        assertTrue(failed.contains("azuOnOriginalLoadFailed(azuOriginalLoadFailures)"))
        val onFailed = edit.substringAfter("private fun azuOnOriginalLoadFailed(").substringBefore("\n    /** 12/30 走查")
        assertTrue(onFailed.contains("org.fossify.gallery.azu.AzuEditLoad.probe({ contentResolver.openInputStream(target) })"))
        assertTrue(onFailed.contains("if (action == org.fossify.gallery.azu.AzuEditLoad.Action.CLOSE) azuCannotOpen() else"))
        val cannot = edit.substringAfter("private fun azuCannotOpen() {").substringBefore("\n    }\n")
        assertTrue(cannot.contains("if (isFinishing || isDestroyed || azuFirstLoadDone) return"))
        assertTrue(cannot.contains(".setMessage(R.string.azu_edit_cannot_open)"))
        assertTrue(cannot.contains(".setOnDismissListener { if (!isFinishing) finish() }"))
        assertTrue(res("values-zh-rTW/azu_strings.xml").contains("<string name=\"azu_edit_cannot_open\">這張圖片打不開"))
    }
}
