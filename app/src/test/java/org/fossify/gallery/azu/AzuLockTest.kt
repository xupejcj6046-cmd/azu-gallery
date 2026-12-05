package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 試用1205-4 問題 3：上鎖資料夾的照片會出現在「我的最愛」（數量、封面、內容都要過濾） */
class AzuLockTest {
    private val locked = setOf("/storage/emulated/0/Pictures/祕密")
    private val isProtected: (String) -> Boolean = { it in locked }

    private val favorites = listOf(
        "/storage/emulated/0/DCIM/Camera/a.jpg",
        "/storage/emulated/0/Pictures/祕密/b.jpg",
        "/storage/emulated/0/Pictures/祕密/sub/c.jpg",
        "/storage/emulated/0/Pictures/祕密.jpg",
    )

    @Test
    fun parentOf_isTheFolderThePhotoIsIn() {
        assertEquals("/storage/emulated/0/Pictures/祕密", AzuLock.parentOf("/storage/emulated/0/Pictures/祕密/b.jpg"))
        assertEquals("", AzuLock.parentOf("b.jpg"))
    }

    @Test
    fun photoInLockedFolder_isLocked() {
        assertTrue(AzuLock.inLockedFolder("/storage/emulated/0/Pictures/祕密/b.jpg", isProtected))
        assertFalse(AzuLock.inLockedFolder("/storage/emulated/0/DCIM/Camera/a.jpg", isProtected))
        // 名字開頭一樣的檔案不算在上鎖資料夾裡
        assertFalse(AzuLock.inLockedFolder("/storage/emulated/0/Pictures/祕密.jpg", isProtected))
        // 跟相簿上鎖的規則一樣：子資料夾自己沒上鎖就不算
        assertFalse(AzuLock.inLockedFolder("/storage/emulated/0/Pictures/祕密/sub/c.jpg", isProtected))
    }

    @Test
    fun favorites_contentAndCount_skipLockedPhotos() {
        val visible = AzuLock.withoutLocked(favorites, { it }, isProtected)
        assertEquals(3, visible.size)
        assertFalse(visible.contains("/storage/emulated/0/Pictures/祕密/b.jpg"))
    }

    @Test
    fun favorites_cover_isNeverALockedPhoto() {
        // 封面取的是過濾後清單的第一張；上鎖那張排第一也不能當封面
        val sorted = listOf("/storage/emulated/0/Pictures/祕密/b.jpg", "/storage/emulated/0/DCIM/Camera/a.jpg")
        val cover = AzuLock.withoutLocked(sorted, { it }, isProtected).firstOrNull()
        assertEquals("/storage/emulated/0/DCIM/Camera/a.jpg", cover)
    }

    @Test
    fun allFavoritesLocked_meansNoFavoritesFolder() {
        val onlyLocked = listOf("/storage/emulated/0/Pictures/祕密/b.jpg")
        assertTrue(AzuLock.withoutLocked(onlyLocked, { it }, isProtected).isEmpty())
    }

    @Test
    fun nothingLocked_keepsEverything() {
        assertEquals(favorites, AzuLock.withoutLocked(favorites, { it }) { false })
    }
}
