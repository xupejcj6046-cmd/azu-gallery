package org.fossify.gallery.azu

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
     * 等授權回來之後（已經重新拿到操作鎖）能不能照原本準備的寫：這張還是等之前看到的那一份（[seen]），而且這次登記的
     * 拍攝時間還在（[takenHeld]：AzuTakenKeep.renew，順便重新起算保留時間；[takenOp] 是 0 = 這次沒登記）。
     * Android 11 以上 App 本來就不寫拍攝時間（[writesTaken] = false），登記不在了也照寫
     */
    fun mayWriteAfterWait(seen: Version?, now: Version, takenOp: Long, takenHeld: () -> Boolean, writesTaken: Boolean): Boolean =
        same(seen, now) && (takenOp == 0L || takenHeld() || !writesTaken)
}
