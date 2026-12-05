package org.fossify.commons.helpers

/**
 * Azu 相簿：看圖頁、多選按「編輯」時直接開自己的編輯器，不經過系統的「打開方式」
 * （試用1205-4 問題 6：每次都要在阿梓相簿／手機內建相簿之間多選一次）。
 * 「用其他 App 編輯」（forceChooser）照樣跳選擇器；自己的編輯器接不了這種檔案時也照舊交給系統。
 */
object AzuEditorTarget {
    fun useOwnEditor(forceChooser: Boolean, preferOwn: Boolean, ownEditorResolves: Boolean): Boolean =
        !forceChooser && preferOwn && ownEditorResolves
}
