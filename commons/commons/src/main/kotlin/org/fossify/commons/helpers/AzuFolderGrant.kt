package org.fossify.commons.helpers

/**
 * Azu 相簿（azu27 第十一輪，Codex 抽查 B A3）：系統替 App 保留的資料夾授權（persistedUriPermissions）算不算「可以寫」。
 * 純邏輯，不碰 Android（單元測試直接跑）；接上系統的地方見 Context.hasProperStoredFirstParentUri。
 */
object AzuFolderGrant {
    /** 系統保留的一筆授權：[uri] 授權的網址、[write] 有沒有寫入權限 */
    class Kept(val uri: String, val write: Boolean)

    /**
     * [wanted] 這個資料夾有沒有保留著可以寫的授權：網址要一樣，而且那一筆有寫入權限。
     * 只有讀取權限的不算（同一個網址有好幾筆時，只要其中一筆能寫就算）
     */
    fun writable(wanted: String, kept: List<Kept>): Boolean = kept.any { it.uri == wanted && it.write }
}
