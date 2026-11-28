package org.fossify.gallery.azu

import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.gallery.R

/** Azu 相簿：一次搬移或刪除達到這個張數，就一定要再確認一次（就算勾過「不再詢問」）。 */
const val AZU_BULK_CONFIRM_COUNT = 10

/** 搬移很多張照片前，顯示張數再確認。 */
fun BaseSimpleActivity.azuConfirmMoveItems(count: Int, callback: () -> Unit) {
    if (count < AZU_BULK_CONFIRM_COUNT) {
        callback()
        return
    }
    ConfirmationDialog(this, getString(R.string.azu_confirm_move_items, count)) { callback() }
}

/** 搬移整個資料夾前，一律確認。 */
fun BaseSimpleActivity.azuConfirmMoveFolders(count: Int, callback: () -> Unit) {
    ConfirmationDialog(this, getString(R.string.azu_confirm_move_folders, count)) { callback() }
}

/** 隱藏前，說清楚隱藏是什麼、怎麼找回來。 */
fun BaseSimpleActivity.azuWarnBeforeHide(callback: () -> Unit) {
    ConfirmationDialog(this, getString(R.string.azu_hide_warning)) { callback() }
}
