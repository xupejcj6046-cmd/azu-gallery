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
    /** 贊助連結（azu23：Ko-fi）。只放在「關於」頁，點了用外部瀏覽器開；沒設定就不顯示 */
    var donateUrl: String? = null
    /** 綠界贊助（台灣：信用卡／超商／ATM），放在 Ko-fi 旁邊 */
    var donateEcpayUrl: String? = null
}
