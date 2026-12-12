package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 改名是「原檔 → 暫時檔名 → 新名字」兩步；中間被關掉時，下次開 App 要修好 */
class AzuRenameJournalTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // 每次執行（程序）一個隨機識別碼；不用 PID：重開機後 PID 可能跟上次一樣
    private val deadRun = "run-old"
    private val myRun = "run-now"

    private fun setup(): Triple<File, File, File> {
        val dir = tmp.newFolder("DCIM")
        AzuRenameJournal.init(tmp.newFolder("files"), session = deadRun)
        return Triple(File(dir, "IMG_1.jpg"), File(dir, "temp123456"), File(dir, "貓_001.jpg"))
    }

    private fun recover() = AzuRenameJournal.recover(currentSession = myRun)

    @Test
    fun killedAfterFirstStep_finishesRename() {
        val (old, temp, new) = setup()
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        temp.writeText("photo")            // 原檔已經改成暫時檔名，第二步沒做
        val log = recover()
        assertTrue(new.isFile)
        assertEquals("photo", new.readText())
        assertFalse(temp.exists())
        assertEquals(1, log.size)
        assertEquals(AzuRenameJournal.Done.FINISHED, log[0].done)
        assertEquals(new.path, log[0].finalPath)
    }

    @Test
    fun killedAfterFirstStep_newNameTaken_goesBackToOldName() {
        val (old, temp, new) = setup()
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        temp.writeText("photo")
        new.writeText("someone else")      // 新名字在這期間被別的檔佔走：不能蓋掉
        val log = recover()
        assertEquals("photo", old.readText())
        assertEquals("someone else", new.readText())
        assertFalse(temp.exists())
        assertEquals(AzuRenameJournal.Done.REVERTED, log[0].done)
    }

    @Test
    fun killedBeforeFirstStep_removesEmptyPlaceholderOnly() {
        val (old, temp, new) = setup()
        old.writeText("photo")
        temp.createNewFile()               // 建好空白暫時檔，原檔還沒搬
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        val log = recover()
        assertEquals("photo", old.readText())
        assertFalse(temp.exists())
        assertFalse(new.exists())
        assertEquals(AzuRenameJournal.Done.CLEANED, log[0].done)
    }

    @Test
    fun neverDeletesANonEmptyTempWhenOriginalStillThere() {
        // 原檔還在、暫時檔卻有內容：搞不清楚是什麼，絕不刪
        val (old, temp, new) = setup()
        old.writeText("photo")
        temp.writeText("??")
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        val log = recover()
        assertTrue(temp.exists())
        assertEquals("photo", old.readText())
        assertEquals(AzuRenameJournal.Done.LEFT_ALONE, log[0].done)
    }

    @Test
    fun leftAloneIsRetriedNextTime() {
        // 第一次看不懂（原檔還在、暫存檔有內容）不動，但紀錄要留著；之後情況變了（原檔不在了）就照常修好
        val (old, temp, new) = setup()
        old.writeText("photo")
        temp.writeText("photo")
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        assertEquals(AzuRenameJournal.Done.LEFT_ALONE, recover()[0].done)
        old.delete()
        val log = recover()
        assertEquals(AzuRenameJournal.Done.FINISHED, log[0].done)
        assertEquals("photo", new.readText())
        assertTrue(recover().isEmpty())
        // 看不懂的那次只記一行，不會每次開 App 都記
        assertEquals(1, AzuRenameJournal.logFile()!!.readLines().count { it.contains("沒動") })
    }

    @Test
    fun completedRenameLeavesNothingToDo() {
        val (old, temp, new) = setup()
        val entry = AzuRenameJournal.begin(old.path, temp.path, new.path)
        new.writeText("photo")
        AzuRenameJournal.end(entry)
        assertTrue(recover().isEmpty())
        assertEquals("photo", new.readText())
    }

    @Test
    fun entriesOfTheRunningAppAreNotTouched() {
        val (old, temp, new) = setup()
        AzuRenameJournal.init(File(tmp.root, "files"), session = myRun)   // 這次執行自己正在改的
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        temp.writeText("photo")
        assertTrue(recover().isEmpty())
        assertTrue(temp.exists())
    }

    @Test
    fun logIsKept() {
        val (old, temp, new) = setup()
        AzuRenameJournal.begin(old.path, temp.path, new.path)
        temp.writeText("photo")
        recover()
        val text = AzuRenameJournal.logFile()!!.readText()
        assertTrue(text.contains(temp.path))
        assertTrue(text.contains(new.path))
    }

    // ── 批次改名互換名字（1.jpg ↔ 3.jpg）：1 → 暫時名、3 → 1、暫時名 → 3。暫時名那一步記成 swap ──

    @Test
    fun swapKilledAfterPartnerMovedIn_finishesToNewName() {
        // 1 已經搬到暫時名、3 也已經搬進 1：原名被另一張佔走是正常的，新名字（3）空著就搬過去
        val (old, temp, new) = setup()
        temp.writeText("mine")
        AzuRenameJournal.begin(old.path, temp.path, new.path, swap = true)
        old.writeText("partner")
        val log = recover()
        assertEquals("mine", new.readText())
        assertEquals("partner", old.readText())
        assertFalse(temp.exists())
        assertEquals(AzuRenameJournal.Done.FINISHED, log[0].done)
        assertTrue(log[0].swap)   // App 要照「暫時名 → 新名字」搬最愛、標籤（紀錄已經跟到暫時名了）
    }

    @Test
    fun swapTempWithEmptyPhoto_neverDeleted() {
        // 互換時暫時名上一定是使用者的照片（不是我們建的空白佔位檔）：0 位元組的照片也不能當成空白暫時檔刪掉
        // （azu23 模擬器實測：砍掉後重開，3 張被當成空白暫時檔刪了）
        val (old, temp, new) = setup()
        temp.writeText("")
        AzuRenameJournal.begin(old.path, temp.path, new.path, swap = true)
        old.writeText("partner")
        val log = recover()
        assertTrue(new.exists())
        assertEquals(0L, new.length())
        assertEquals("partner", old.readText())
        assertEquals(AzuRenameJournal.Done.FINISHED, log[0].done)
    }

    @Test
    fun swapTempWithEmptyPhoto_newNameTaken_leftAlone() {
        val (old, temp, new) = setup()
        temp.writeText("")
        AzuRenameJournal.begin(old.path, temp.path, new.path, swap = true)
        old.writeText("partner")
        new.writeText("someone else")
        assertEquals(AzuRenameJournal.Done.LEFT_ALONE, recover()[0].done)
        assertTrue(temp.exists())   // 留著，不刪
        assertEquals("someone else", new.readText())
    }

    @Test
    fun swapNewNameTaken_leftAloneAndRetriedLater() {
        val (old, temp, new) = setup()
        temp.writeText("mine")
        AzuRenameJournal.begin(old.path, temp.path, new.path, swap = true)
        old.writeText("partner")
        new.writeText("someone else")
        assertEquals(AzuRenameJournal.Done.LEFT_ALONE, recover()[0].done)
        assertEquals("someone else", new.readText())   // 不能蓋掉
        assertEquals("partner", old.readText())
        assertEquals("mine", temp.readText())
        // 之後新名字空出來了：還記得是 swap（記號在「已記錄」後也要留著）
        new.delete()
        val log = recover()
        assertEquals(AzuRenameJournal.Done.FINISHED, log[0].done)
        assertTrue(log[0].swap)
        assertEquals("mine", new.readText())
    }

    @Test
    fun swapKilledAfterFirstStepOnly_goesBack() {
        // 只做了 1 → 暫時名，3 還在：改回原名，App 要把紀錄從暫時名搬回原名
        val (old, temp, new) = setup()
        temp.writeText("mine")
        new.writeText("partner still here")
        AzuRenameJournal.begin(old.path, temp.path, new.path, swap = true)
        val log = recover()
        assertEquals("mine", old.readText())
        assertEquals("partner still here", new.readText())
        assertEquals(AzuRenameJournal.Done.REVERTED, log[0].done)
        assertTrue(log[0].swap)
    }
}
