package org.fossify.commons.helpers

import android.app.Activity

/**
 * Azu 相簿：App 設定這些，「關於」頁就會多出「檢查新版本」「這版更新了什麼」，
 * 沒設定時維持 Fossify 原本的樣子。（連點版本號的彩蛋 12/05 先拿掉，見決策紀錄）
 */
object AzuAboutHooks {
    var checkForUpdates: ((Activity) -> Unit)? = null
    var showWhatsNew: ((Activity) -> Unit)? = null
    var reportProblem: ((Activity) -> Unit)? = null
}
