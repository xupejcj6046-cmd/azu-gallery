# 阿梓相簿

阿梓相簿（以前叫 Azu 相簿，2026 年 12 月改名）是 [Fossify Gallery](https://github.com/FossifyOrg/Gallery) 的修改版，**不是 Fossify 官方版本**，也跟 Fossify 團隊沒有關係。以 GPL-3.0 授權釋出。

和原版不同的地方：

- **看本模式**：資料夾選單裡的「當成一本書看」，可以捲動（條漫）或翻頁（右翻左／左翻右），每個資料夾記住看到第幾頁（捲動模式連看到那一頁的哪裡也記）。下面有拖曳條可以直接跳頁；左下角「⋮」可以開「用音量鍵翻頁」、關「螢幕保持恆亮」；看到最後一頁可以直接接著看同一層的下一個資料夾。
- **降低刪錯**：「跳過回收桶」不會被記住、一次刪或搬 10 張以上一定確認、隱藏前說明；修掉改名失敗時會刪掉原檔的錯誤；改名改到一半 App 被關掉，下次打開會自動改好。
- **搜尋**：除了檔名，還可以打多個關鍵字、資料夾名稱、日期（2026-11、昨天、上個月）、類型（影片、截圖、編輯過、最愛）。不連網、不看圖片內容。
- **標籤**：照片選單裡的「標籤」可以加（長按多選可以一次加）；搜尋時打標籤名稱或「#標籤」就找得到；主畫面選單的「標籤」可以看全部。標籤只存在 App 裡，不會改到照片檔案；照片被別的 App 搬走或改名，標籤會跟過去（用檔案大小和修改時間認，認不出唯一的一張就不接）。
- **分享時去掉位置資訊**：分享照片和影片時預設會先去掉拍攝地點（做一份複本，原檔不動；處理 JPG、PNG、WebP、HEIC、AVIF、DNG 和 MP4、MOV），可以在設定關掉。
- **小功能**：資料夾選單的「只看最愛」；動態相片多一顆播放鍵；回收桶保留天數可以改（7～90 天，或不自動清除）；從看圖頁返回時相簿會停在剛看的那張。
- **高更新率**：螢幕支援 90／120 Hz 的手機，會要求用最高的更新率（可以在設定關掉）。
- **直接看漫畫壓縮檔（zip／cbz、rar／cbr、7z／cb7）**：主畫面選單的「打開漫畫檔」，或在檔案管理員點檔案選「阿梓相簿（看漫畫）」。用的就是看本模式，會記住看到哪一頁，同一個資料夾裡的其他漫畫檔可以「上一本／下一本」。「打開漫畫檔」會先列出最近看過的漫畫，點一下接著看。有密碼的檔和分卷壓縮打不開。
- **AI 看圖搜尋（實驗功能，預設關閉）**：到設定打開後，App 會把照片掃一遍，之後搜尋「貓」「海邊」「收據」「動漫」這類的詞，或一句描述（「紅色的車」「海邊的狗」「a cat sleeping on a laptop」），就能找到內容符合的照片。全部在手機裡完成、不連網、只讀不改照片。三百多個常見的詞最準（設定裡看得到清單）；描述用英文最好，中文描述要用清單裡的詞和常見的顏色、數量、動作組成。不是每張都找得到。
- **搜尋圖片上的字（實驗功能，預設關閉）**：到設定打開「搜尋圖片上的字」後，App 會在手機上把照片裡的字讀一遍（梗圖、截圖、漫畫的直排字都可以），之後在搜尋框打圖上的字就找得到。繁體、簡體互通，標點和大小寫不用打對。全部在手機裡完成、不連網、只讀不改照片；上鎖和隱藏的資料夾不讀。第一次讀完要一段時間（中階手機平均每張約 1.7 秒），App 關著時只在充電時繼續讀。讀的時候 App 的記憶體會多用約 200 MB（最高約 300 MB），讀完就放掉；關著這個功能時跟沒有這個功能的舊版差不多；讀好的字很小（2,000 多張約 0.6 MB）。日文（橫排、直排）也讀得到，彎曲排列的字讀不到。搜尋結果左下角會標出是「圖上的字」還是「AI 看圖」找到的。
- **回報問題**：「關於」頁的「回報問題」會整理出手機型號、系統版本、App 版本和上次閃退的錯誤訊息，按「傳送」開回報表單（內容先填好、不用登入），或按「複製」自己貼。不會自動送出。
- **不跳視窗**：沒有評分、捐款視窗；選「僅媒體」後不再一直要所有檔案權限。
- **繁體中文**：改成台灣用語。

支援的裝置：Android 8.0 以上的手機和平板（ARM 處理器，也就是幾乎所有的手機；從 1.14.3-azu16 起安裝檔不再放 x86 的程式庫，Intel 處理器的裝置要靠系統的轉譯才能跑）。在模擬器上測過 Android 8、11、14、17 和 10 吋平板；各品牌自己改過的系統（Sharp、三星、小米、OPPO…）沒辦法模擬，只能模擬它們常見的差異（比較窄的螢幕、字體調大、瀏海、手勢導覽、沒有系統的資料夾選擇器），並對照原版 Fossify Gallery 上各品牌使用者回報過的問題。遇到問題請回報手機型號和 Android 版本。

下載：到 [Releases](../../releases) 下載 APK。套件名稱是 `com.azucat.gallery`，可以和原版 Fossify Gallery 同時安裝。

修改清單和編譯方法見 [AZU-NOTICE.md](AZU-NOTICE.md)。

---

以下是上游 Fossify Gallery 的原始說明（下載連結指向 Fossify 官方版，不是 阿梓相簿）。

# Fossify Gallery

<img alt="Logo" src="graphics/icon.webp" width="120" />

<a href='https://play.google.com/store/apps/details?id=org.fossify.gallery'><img alt='Get it on Google Play' src='https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png' height=80/></a> <a href="https://f-droid.org/en/packages/org.fossify.gallery/"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on-en.svg" alt="Get it on F-Droid" height=80/></a> <a href="https://apt.izzysoft.de/fdroid/index/apk/org.fossify.gallery"><img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" alt="Get it on IzzyOnDroid" height=80/></a>

Unleash memories, not personal data. Fossify Gallery is the ultimate photo and video app that's as powerful as it is private. No ads, no unnecessary permissions – just a seamless experience tailored for you.

**🖼️ PHOTO EDITING AT YOUR FINGERTIPS:**  
Enhance your photos with our basic yet powerful photo editor. Crop, resize, rotate, flip, draw, and apply stunning filters, all without compromising your privacy. Take control of your memories like never before.

**🌐 PRIVACY FIRST, ALWAYS:**  
Your privacy matters. Ditch the data-hungry giants. Fossify Gallery puts you in control. Strip away EXIF metadata like GPS coordinates and camera details, keeping your memories yours, and yours alone.

**🔒 SUPERIOR SECURITY:**  
Lock down your memories with pin, pattern, or fingerprint protection. Secure specific photos, videos, or the entire app – you decide who gets access. Peace of mind, guaranteed.

**🔄 RECOVER WITH EASE:**  
Breathe easy, accidents happen! Fossify Gallery's built-in recycle bin lets you recover deleted photos and videos in seconds. No more lost treasures, just pure relief.

**🎨 YOUR GALLERY, YOUR STYLE:**  
Customize the look, feel, and functionality to match your style. From UI themes to function buttons, Fossify Gallery gives you the creative freedom you crave.

**📷 UNIVERSAL FORMAT FREEDOM:**  
JPEG, JPEG XL, PNG, MP4, MKV, RAW, SVG, GIF, AVIF, videos, and more – we've got your memories covered, in any format you choose. No restrictions, just limitless possibilities.

**✨ MATERIAL DESIGN WITH DYNAMIC THEMES:**  
Experience the beauty of intuitive material design with dynamic themes. Want more? Dive into custom themes and make your gallery truly unique.

➡️ Explore more Fossify apps: https://www.fossify.org<br>
➡️ Open-Source Code: https://www.github.com/FossifyOrg<br>
➡️ Join the community on Reddit: https://www.reddit.com/r/Fossify<br>
➡️ Connect on Telegram: https://t.me/Fossify

<div align="center">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png" width="30%">
</div>
