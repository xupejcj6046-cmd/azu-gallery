package org.fossify.commons.helpers

/**
 * azu27 第五輪（Codex 第 20 項）：記憶卡（Android 8～10 走 SAF）改名之後，核對真的改成要的名字、是同一張。
 * 文件提供者遇到同名、不能用的字會自己換成別的名字；原本只看新名字在不在，可能把舊照片的拍攝日期登記到不相干的檔、改到別張的媒體庫紀錄。
 */
object AzuRenameCheck {
    /**
     * [actualName] 系統回傳的新文件的名字（沒回傳、查不到是 null）；[newExists]、[newSize] 新路徑在不在、多大；
     * [sizeBefore] 改名前的大小；[oldGone] 舊路徑不在了（只改大小寫的呼叫端傳 true：記憶卡不分大小寫，舊路徑一定「還在」）
     */
    fun renamedAsAsked(expectedName: String, actualName: String?, newExists: Boolean, newSize: Long, sizeBefore: Long, oldGone: Boolean): Boolean =
        (actualName == null || actualName == expectedName) && newExists && newSize == sizeBefore && oldGone
}
