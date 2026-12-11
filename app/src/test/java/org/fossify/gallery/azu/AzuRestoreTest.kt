package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 回收桶還原：確定整份放回去了才刪回收桶那份；還原失敗、只還原一半、同名多份都不能刪錯 */
class AzuRestoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val bytes = ByteArray(5000) { (it % 251).toByte() }

    private fun setup(): Triple<File, File, File> {
        val root = tmp.newFolder("files", ".trash")
        val trash = File(root, "storage/emulated/0/DCIM/Camera/a.jpg").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val dest = File(tmp.root, "storage/emulated/0/DCIM/Camera/a.jpg").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        return Triple(root, trash, dest)
    }

    @Test
    fun fullRestoreRemovesTrashCopyAndEmptyFolders() {
        val (root, trash, dest) = setup()
        assertTrue(AzuRestore.removeTrashCopy(trash, root, bytes.size.toLong(), dest))
        assertFalse(trash.exists())
        // 回收桶裡空掉的資料夾一起拿掉，但回收桶本身留著
        assertFalse(File(root, "storage").exists())
        assertTrue(root.isDirectory)
        // 還原好的那份完全沒動
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test
    fun partialCopyKeepsTrash() {
        val (root, trash, dest) = setup()
        dest.writeBytes(bytes.copyOf(1000)) // 只寫了一半
        assertFalse(AzuRestore.removeTrashCopy(trash, root, bytes.size.toLong(), dest))
        assertTrue(trash.exists())
    }

    @Test
    fun copiedLessThanSourceKeepsTrash() {
        val (root, trash, dest) = setup()
        assertFalse(AzuRestore.removeTrashCopy(trash, root, 1000L, dest))
        assertTrue(trash.exists())
    }

    @Test
    fun missingDestinationKeepsTrash() {
        val (root, trash, dest) = setup()
        dest.delete()
        assertFalse(AzuRestore.removeTrashCopy(trash, root, bytes.size.toLong(), dest))
        assertTrue(trash.exists())
    }

    @Test
    fun outsideRecycleBinIsNeverDeleted() {
        val (root, _, dest) = setup()
        val outside = File(tmp.root, "other/a.jpg").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        assertFalse(AzuRestore.removeTrashCopy(outside, root, bytes.size.toLong(), dest))
        assertTrue(outside.exists())
        // 用 .. 繞出去也不行
        val sneaky = File(root, "../../other/a.jpg")
        assertFalse(AzuRestore.removeTrashCopy(sneaky, root, bytes.size.toLong(), dest))
        assertTrue(outside.exists())
    }

    @Test
    fun sameFileAsDestinationIsNeverDeleted() {
        val (root, trash, _) = setup()
        assertFalse(AzuRestore.removeTrashCopy(trash, root, bytes.size.toLong(), trash))
        assertTrue(trash.exists())
    }

    @Test
    fun sameNameCopiesOnlyRemoveTheRestoredOne() {
        val (root, trash, dest) = setup()
        // 同一個路徑刪過兩次：回收桶裡有 a.jpg 和 a(1).jpg
        val older = File(trash.parentFile, "a(1).jpg").apply { writeBytes(bytes) }
        assertTrue(AzuRestore.removeTrashCopy(trash, root, bytes.size.toLong(), dest))
        assertFalse(trash.exists())
        assertTrue(older.exists())
        assertEquals(bytes.size.toLong(), older.length())
        assertTrue(older.parentFile!!.isDirectory)
    }

    @Test
    fun directoryOrRootIsNeverDeleted() {
        val (root, trash, dest) = setup()
        assertFalse(AzuRestore.removeTrashCopy(trash.parentFile!!, root, bytes.size.toLong(), dest))
        assertFalse(AzuRestore.removeTrashCopy(root, root, bytes.size.toLong(), dest))
        assertTrue(trash.exists())
    }
}
