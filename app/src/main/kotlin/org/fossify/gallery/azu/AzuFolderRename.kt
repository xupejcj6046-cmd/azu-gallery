package org.fossify.gallery.azu

import android.content.Context
import com.google.gson.Gson
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.favoritesDB
import org.fossify.gallery.models.AlbumCover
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
        AzuRecentBooks.moveFolder(context, oldDir, newDir)
        AzuBookCovers.moveFolder(context, oldDir, newDir) // azu23：裡面壓縮檔的自訂封面
    } catch (ignored: Exception) {
    }
    // 這個資料夾自己的設定也接過去。原本改名之後這些全部掉回預設值，
    // 其中「上鎖」最要緊：上鎖的資料夾一改名就變成沒鎖（實測過釘選會掉，其他幾項是同一種存法）。
    try {
        val config = context.config
        if (config.isFolderProtected(oldDir)) {
            config.addFolderProtection(newDir, config.getFolderProtectionHash(oldDir), config.getFolderProtectionType(oldDir))
            config.removeFolderProtection(oldDir)
        }
        if (config.pinnedFolders.contains(oldDir)) {
            config.removePinnedFolders(setOf(oldDir))
            config.addPinnedFolders(setOf(newDir))
        }
        val covers = config.parseAlbumCovers()
        if (covers.any { it.path == oldDir }) {
            config.albumCovers = Gson().toJson(covers.map { cover ->
                if (cover.path != oldDir) {
                    cover
                } else {
                    AlbumCover(newDir, if (cover.tmb.startsWith(prefix)) "$newDir/${cover.tmb.substring(prefix.length)}" else cover.tmb)
                }
            })
        }
        if (config.hasCustomSorting(oldDir)) {
            config.saveCustomSorting(newDir, config.getFolderSorting(oldDir))
            config.removeCustomSorting(oldDir)
        }
        if (config.hasCustomGrouping(oldDir)) {
            config.saveFolderGrouping(newDir, config.getFolderGrouping(oldDir))
            config.removeFolderGrouping(oldDir)
        }
        val viewType = config.getFolderViewType(oldDir)
        if (viewType != config.viewTypeFiles) {
            config.saveFolderViewType(newDir, viewType)
            config.removeFolderViewType(oldDir)
        }
    } catch (ignored: Exception) {
    }
}
