package org.fossify.gallery.azu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * azu24 測試者回饋「垃圾桶放資料夾那邊比較方便」：原本回收桶只有「裡面有東西」時才出現在資料夾列表，
 * 空的時候列表上沒有、主選單也沒有入口（主選單的入口只在設定關掉「在資料夾列表顯示」時才出現）。
 */
class AzuRecycleBinTileTest {
    private val folders = listOf("/storage/emulated/0/DCIM/Camera", "favorites")

    @Test
    fun emptyBinStillGetsATile() {
        assertTrue(AzuRecycleBinTile.shouldAdd(true, true, false, "", folders))
    }

    @Test
    fun noDuplicateWhenBinHasItems() {
        assertFalse(AzuRecycleBinTile.shouldAdd(true, true, false, "", folders + "recycle_bin"))
    }

    @Test
    fun respectsSettingsAndPickers() {
        assertFalse(AzuRecycleBinTile.shouldAdd(false, true, false, "", folders))  // 沒用回收桶
        assertFalse(AzuRecycleBinTile.shouldAdd(true, false, false, "", folders))  // 使用者關掉（設定或長按「隱藏」）
        assertFalse(AzuRecycleBinTile.shouldAdd(true, true, true, "", folders))    // 別的 App 叫來挑照片
        assertFalse(AzuRecycleBinTile.shouldAdd(true, true, false, "/storage/emulated/0/DCIM", folders)) // 子資料夾裡面
    }

    @Test
    fun noTileOnAnEmptyPhone() {
        // 手機裡沒有任何照片時，維持原本「找不到媒體」的提示，不要只剩一個回收桶
        assertFalse(AzuRecycleBinTile.shouldAdd(true, true, false, "", emptyList()))
    }
}
