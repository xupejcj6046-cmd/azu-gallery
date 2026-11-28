package org.fossify.commons.extensions

import android.content.Context

// Azu 相簿（Fossify Gallery 的 GPL 衍生版）新增的檔案。
// Fossify Commons 會對「套件名稱不是 org.fossify. 開頭」的 App 做限制：
//   1. 隨機跳「You are using a fake version of the app」視窗
//   2. 跳過 SD 卡／OTG／Android 資料夾的寫入授權流程（刪除、搬移可能失敗）
//   3. 開啟超過 50 次後，主題顏色選擇器直接關閉
// 這裡把 com.azucat. 開頭的套件也當成正式版，其餘行為不變。
fun Context.isFossifyOrAzuPackage(): Boolean =
    packageName.startsWith("org.fossify.", ignoreCase = true) ||
        packageName.startsWith("com.azucat.", ignoreCase = true)

fun isGalleryAppId(applicationId: String): Boolean =
    applicationId.removeSuffix(".debug") in setOf("org.fossify.gallery", "com.azucat.gallery")
