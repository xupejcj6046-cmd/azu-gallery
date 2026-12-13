package org.fossify.gallery.azu

import android.content.Context
import org.fossify.gallery.helpers.LOCATION_INTERNAL
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.models.Directory

/**
 * azu24：資料夾列表一直放著回收桶（測試者回饋「垃圾桶放資料夾那邊比較方便」）。
 *
 * Fossify 原本：回收桶只有「裡面有東西」時才出現在資料夾列表；空的時候列表上沒有，
 * 主選單的「開啟回收桶」又只在設定關掉「在資料夾列表顯示回收桶」時才出現，所以空的時候主畫面找不到入口。
 * 現在學 Google 相簿、小米相簿：空的也放一格。使用者自己關掉（設定，或長按回收桶「隱藏」）就照舊不放，
 * 主選單的入口照舊出現。
 */
object AzuRecycleBinTile {
    /**
     * @param pathPrefix 「群組子資料夾」打開的那一層，空字串是最上層
     * @param paths 這次要顯示的資料夾（還沒加回收桶）
     */
    fun shouldAdd(useBin: Boolean, showAtFolders: Boolean, thirdParty: Boolean, pathPrefix: String, paths: List<String>): Boolean {
        if (!useBin || !showAtFolders || thirdParty || pathPrefix.isNotEmpty()) return false
        if (paths.isEmpty()) return false // 手機裡沒有照片時，維持原本「找不到媒體」的提示
        return RECYCLE_BIN !in paths
    }

    /** 空的回收桶格子：沒有封面，畫面上放垃圾桶圖示（DirectoryAdapter） */
    fun emptyBin(context: Context) = Directory().apply {
        path = RECYCLE_BIN
        name = context.getString(org.fossify.commons.R.string.recycle_bin)
        location = LOCATION_INTERNAL
    }
}
