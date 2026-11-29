package org.fossify.commons.helpers

import android.app.Activity

/**
 * Azu 相簿：App 設定這兩個，「關於」頁就會多出「檢查新版本」「這版更新了什麼」，
 * 點版本號也會檢查新版本。沒設定時維持 Fossify 原本的樣子。
 */
object AzuAboutHooks {
    var checkForUpdates: ((Activity) -> Unit)? = null
    var showWhatsNew: ((Activity) -> Unit)? = null
}
