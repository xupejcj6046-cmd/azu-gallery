package org.fossify.commons.helpers

/**
 * azu27 第五輪（Codex 第 20 項）：記憶卡（Android 8～10 走 SAF）改名之後，核對真的改成要的名字、是同一張。
 * 文件提供者遇到同名、不能用的字會自己換成別的名字；原本只看新名字在不在，可能把舊照片的拍攝日期登記到不相干的檔、改到別張的媒體庫紀錄。
 */
object AzuRenameCheck {
    /**
     * [actualName] 系統回傳的新文件的名字（沒回傳、查不到是 null）；[newExists]、[newSize] 新路徑在不在、多大；
     * [sizeBefore] 改名前的大小；[oldGone] 舊路徑不在了（只改大小寫的呼叫端傳 true：記憶卡不分大小寫，舊路徑一定「還在」）；
     * [newWasFree] 改名前新路徑上沒有檔案（只改大小寫的傳 true）。
     * azu27 第六輪（Codex 第 19 項）：查不到實際名字時，只有新路徑原本是空的，才能確定新路徑上那張就是這張
     * （原本查不到名字也照收：新路徑上剛好有一張一樣大的別張，會把這張的拍攝時間登記過去）。
     *
     * azu27 第七輪（Codex 第 29 項）：系統沒回報名字的時候（系統丟 FileNotFoundException 其實改好了、或查不到新文件的名字），
     * 「新路徑原本是空的、現在有一張一樣大的、舊路徑不在了」還是證明不了那就是這張（系統把這張改成別的名字、同時新路徑上
     * 出現一張一樣大的別張）；只改大小寫的時候這三項更是一定成立（記憶卡不分大小寫），沒改成也會被當成改好了。
     * 所以系統沒回報名字時，要有肯定的證據才收：
     * - 一般改名看 [sameFile]：新路徑上的檔就是改名前那個檔（檔案身分一樣，見下面的 [sameFile]）。拿不到身分（null）、
     *   身分不一樣（false）都不收。
     * - 只改大小寫（[caseOnly]）看 [exactName]：資料夾裡實際列出來的名字有大小寫完全一樣的新名字、舊名字不在了
     *   （見 [listedExactly]）。這時檔案身分一定一樣、看不出有沒有改成，所以不看。列不出來（null）不收。
     * [exactName] 確定對不上（false）一律不算改好——系統說改了也一樣。
     * 系統有回報、名字就是要的（回傳的網址指的那份文件現在叫這個名字）照舊收。
     * 核對不過的不登記拍攝時間、不改媒體庫的路徑（呼叫的地方回報沒改成）。
     */
    fun renamedAsAsked(
        expectedName: String, actualName: String?, newExists: Boolean, newSize: Long, sizeBefore: Long, oldGone: Boolean, newWasFree: Boolean,
        sameFile: Boolean?, exactName: Boolean?, caseOnly: Boolean,
    ): Boolean {
        if (!newExists || newSize != sizeBefore || !oldGone) return false
        // 系統自己換成別的名字
        if (actualName != null && actualName != expectedName) return false
        // 資料夾裡實際的名字對不上
        if (exactName == false) return false
        if (actualName == expectedName) return true
        // 系統沒回報名字：要有肯定的證據
        return if (caseOnly) exactName == true else newWasFree && sameFile == true
    }

    /** 改名前、改名後是不是同一個檔（裝置、檔案編號都一樣；大小另外比）；任何一邊拿不到是 null（看不出來） */
    fun sameFile(before: AzuTakenKeep.FileId?, after: AzuTakenKeep.FileId?): Boolean? =
        if (before == null || after == null) null else before.dev == after.dev && before.ino == after.ino

    /**
     * 資料夾實際列出來的名字（[names]；列不出來是 null）裡有沒有大小寫完全一樣的 [expected]。
     * [goneName]（只改大小寫時給舊名字）：舊名字還列得出來就不算——分大小寫的記憶卡上新舊兩個名字可以同時存在，
     * 新名字在不代表這張改成了。
     */
    fun listedExactly(names: Array<String>?, expected: String, goneName: String? = null): Boolean? =
        names?.let { expected in it && (goneName == null || goneName == expected || goneName !in it) }
}
