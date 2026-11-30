package org.fossify.gallery.azu

import android.content.Context
import org.fossify.gallery.extensions.favoritesDB
import org.fossify.gallery.extensions.updateDBMediaPath

/**
 * Azu 相簿：資料夾改名之後，把跟著「檔案路徑」記的東西接到新路徑上。
 * 原本資料夾一改名，裡面照片的「我的最愛」就全部掉了（實測：最愛 14 張，把含 2 張最愛的資料夾改名後剩 12 張），
 * 標籤和看本模式記的頁數也一樣。要在背景執行緒呼叫，而且要在重新掃描資料夾之前。
 */
fun azuFolderRenamed(context: Context, oldDir: String, newDir: String) {
    if (oldDir == newDir) return
    val prefix = "$oldDir/"
    try {
        context.favoritesDB.getFavoritePathsUnder(prefix).forEach { oldPath ->
            context.updateDBMediaPath(oldPath, "$newDir/${oldPath.substring(prefix.length)}")
        }
    } catch (ignored: Exception) {
    }
    try {
        AzuTags.moveFolder(context, oldDir, newDir)
    } catch (ignored: Exception) {
    }
    try {
        ComicReaderActivity.moveFolderPrefs(context, oldDir, newDir)
    } catch (ignored: Exception) {
    }
}
