package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Test

/** 實機 12/25 B：覆蓋原檔後回到看圖頁要停在剛編輯的那張，不是同一個位置的別張 */
class AzuPagerPositionTest {
    private val dir = "/storage/emulated/0/Pictures/測試"

    @Test
    fun followsTheEditedFileWhenTheOrderChanges() {
        // 照修改時間新到舊：編輯前 exif 在第 3 張，覆蓋後修改時間 +1 秒變成最新的，排到第 1 張
        val before = listOf("$dir/plain_4.jpg", "$dir/video_5.mp4", "$dir/exif_1.jpg", "$dir/plain_2.jpg")
        val after = listOf("$dir/exif_1.jpg", "$dir/plain_4.jpg", "$dir/video_5.mp4", "$dir/plain_2.jpg")
        val shown = before[2]
        val pos = AzuPagerPosition.follow(shown, after, 2)
        assertEquals(0, pos)
        assertEquals(shown, after[pos])
    }

    @Test
    fun keepsThePositionWhenTheOrderDidNotChange() {
        val list = listOf("$dir/a.jpg", "$dir/b.jpg", "$dir/c.jpg")
        assertEquals(1, AzuPagerPosition.follow("$dir/b.jpg", list, 1))
    }

    @Test
    fun fallsBackWhenTheFileIsGone() {
        // 刪掉、搬走的那張不在新清單：照舊停在原本的位置（下一張遞補）
        val after = listOf("$dir/a.jpg", "$dir/c.jpg")
        assertEquals(1, AzuPagerPosition.follow("$dir/b.jpg", after, 1))
        assertEquals(1, AzuPagerPosition.follow("", after, 1))
    }

    @Test
    fun matchesPathsIgnoringCaseLikeBefore() {
        val after = listOf("$dir/A.JPG", "$dir/b.jpg")
        assertEquals(0, AzuPagerPosition.follow("$dir/a.jpg", after, 1))
    }

    @Test
    fun prefersTheExactPathOverACaseOnlyMatch() {
        val after = listOf("$dir/IMG.jpg", "$dir/img.jpg")
        assertEquals(1, AzuPagerPosition.follow("$dir/img.jpg", after, 0))
    }
}
