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
}
