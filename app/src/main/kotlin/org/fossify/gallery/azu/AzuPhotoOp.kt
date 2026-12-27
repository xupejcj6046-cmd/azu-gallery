package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import java.io.File
import java.util.concurrent.locks.ReentrantLock

/**
 * azu27 第七輪（Codex 第 16 項）：一張照片的一次操作（編輯存檔、旋轉、縮小、復原原圖）從頭到尾一把鎖。
 * 原本只有「寫」那一小段在寫入鎖裡（AzuSafeWrite）：讀來源、讀 EXIF、記拍攝日期、備份原圖、寫好之後提交日期、
 * 清原圖備份都在鎖外面。同一張照片同時縮小和復原：兩邊都先讀到舊的內容和日期，再輪流拿寫入鎖，
 * 後寫的那個拿舊圖蓋掉先寫的結果，日期的登記也互相蓋掉。
 * - [run]：同一張照片的操作一個接一個做（照實際路徑認；同一個執行緒可以重複拿）。一次要兩張（來源、目的）的照固定順序拿，
 *   不會互相卡死。只在背景執行緒用；裡面叫的回呼不可以再同步開始另一張照片的操作。
 * - 等使用者授權的時候不佔著鎖（不知道要等多久，而且回來時是另一個執行緒）：等之前記下這張的版本（[versionOf]），
 *   回來之後在鎖裡再看一次（[same]），變了就不寫——手上那份要寫的內容是照舊的那一份做的。
 */
object AzuPhotoOp {
    private val locks = HashMap<String, ReentrantLock>()

    private fun keyOf(path: String): String = try {
        File(path).canonicalPath
    } catch (_: Exception) {
        File(path).absolutePath
    }

    private fun lockOf(key: String): ReentrantLock = synchronized(locks) { locks.getOrPut(key) { ReentrantLock() } }

    fun <T> run(path: String, block: () -> T): T = run(listOf(path), block)

    /** [paths] 每一張的操作鎖都拿到才做 [block]（同一張寫兩次、寫法不同的只算一張） */
    fun <T> run(paths: List<String>, block: () -> T): T {
        val held = paths.map(::keyOf).distinct().sorted().map(::lockOf)
        held.forEach { it.lock() }
        try {
            return block()
        } finally {
            held.asReversed().forEach { it.unlock() }
        }
    }

    /**
     * 這個執行緒現在是不是拿著 [paths] 每一張的操作鎖。流程的入口用：還沒拿就 [run] 拿了再進來一次
     * （整個函式的內容不用多縮一層，中途 return 的寫法也不用改）
     */
    fun holds(paths: List<String>): Boolean = paths.all { lockOf(keyOf(it)).isHeldByCurrentThread }

    /**
     * 一張照片某一刻的樣子：App 寫過它幾次（[gen]，同一次開 App 期間，見 AzuSafeWrite.writeGen）、大小、修改時間。
     * 檔案不在：大小 -1、時間 0
     */
    data class Version(val gen: Long, val size: Long, val time: Long)

    fun versionOf(path: String): Version {
        val f = File(path)
        val there = f.isFile
        return Version(AzuSafeWrite.writeGen(path), if (there) f.length() else -1L, if (there) f.lastModified() else 0L)
    }

    /** 兩次看到的是不是同一份（[then] 是 null = 當初沒記，不比） */
    fun same(then: Version?, now: Version): Boolean = then == null || then == now

    /**
     * [baselineForSave] 的結果。[seen]：這次存檔「存檔前看到的那一份」（之後等授權回來要核對的，見 [mayWriteAfterWait]）；
     * [opened]：打開編輯器時記的版本現在該是什麼（這次補過修改時間就是補完的那個；沒有開圖版本是 null）
     */
    class Baseline(val seen: Version, val opened: Version?)

    /**
     * azu27 第十二輪（Codex 抽查：Android 11 以上編輯頁第一次「覆蓋原檔」失敗）：存檔一開始（已經在操作鎖裡）照固定的三步做——
     * 1. 先核對開圖時的版本（[opened]；要蓋掉的不是正在編輯的那張、當初沒記到就傳 null，不比）：對不上＝這張從打開編輯器到現在
     *    被寫過，回傳 null（不存）。
     * 2. 補上一次欠的修改時間（[settle]：AzuSafeWrite.settleOwedTime，回傳補成的時間，0＝沒補）。
     * 3. 才記這次存檔的版本。
     * 原本先記版本、進了 AzuSafeWrite.replace 才補：補成的那一下修改時間變了，等授權回來核對版本時被當成「被別人改過」；
     * 開圖時記的版本也從此對不上，同一個編輯頁再按幾次都一樣。
     * 補完版本有變的（而且有開圖版本要顧）：證明得了是這次補成的才認——[settle] 說補成了、現在的修改時間就是它補的那個值、
     * 大小和 App 寫過的次數都沒變、檔案身分（[idOf]）補之前和補之後是同一個。認了，開圖版本才跟著換成補完的；
     * 有一樣證明不了就回傳 null，照「被改過」處理（不能只因為「差的只有修改時間」就放行）。
     * 補之前就讀不到檔案身分的（之後一定證明不了）：這裡先不補，版本照現在的記——證明不了就不碰。
     * 沒有開圖版本要顧的（另存到別的檔名上）：補完直接記。等授權回來的核對（[mayWriteAfterWait]）照舊，一樣都沒有放寬
     */
    fun baselineForSave(
        path: String,
        opened: Version?,
        settle: (File) -> Long = AzuSafeWrite::settleOwedTime,
        idOf: (String) -> AzuTakenKeep.FileId? = AzuTakenKeep::fileId,
    ): Baseline? {
        val before = versionOf(path)
        if (!same(opened, before)) return null
        if (opened == null) return Baseline(versionForWrite(path, settle), null)
        val idBefore = idOf(path) ?: return Baseline(before, opened)
        val set = try {
            settle(File(path))
        } catch (e: Exception) {
            0L
        }
        val after = versionOf(path)
        if (after == before) return Baseline(after, opened)
        val ours = set > 0L && AzuMediaDates.sameTime(after.time, set) && after.gen == before.gen && after.size == before.size &&
            idBefore == idOf(path)
        return if (ours) Baseline(after, after) else null
    }

    /**
     * 沒有開圖版本要顧的流程（縮小、復原原圖）記「動手前看到的那一份」：一樣先補上一次欠的修改時間、再記版本
     * （azu27 第十二輪；同一個根因，見 [baselineForSave]）
     */
    fun versionForWrite(path: String, settle: (File) -> Long = AzuSafeWrite::settleOwedTime): Version {
        try {
            settle(File(path))
        } catch (e: Exception) {
        }
        return versionOf(path)
    }

    /**
     * 等授權回來之後（已經重新拿到操作鎖）能不能照原本準備的寫：這張還是等之前看到的那一份（[seen]），而且這次登記的
     * 拍攝時間還在（[takenHeld]：AzuTakenKeep.renew，順便重新起算保留時間；[takenOp] 是 0 = 這次沒登記）。
     * Android 11 以上 App 本來就不寫拍攝時間（[writesTaken] = false），登記不在了也照寫
     */
    fun mayWriteAfterWait(seen: Version?, now: Version, takenOp: Long, takenHeld: () -> Boolean, writesTaken: Boolean): Boolean =
        same(seen, now) && (takenOp == 0L || takenHeld() || !writesTaken)
}
