# 阿梓相簿：來源與授權

阿梓相簿是 [Fossify Gallery](https://github.com/FossifyOrg/Gallery) 的修改版（衍生作品），不是 Fossify 官方版本，也跟 Fossify 團隊沒有關係。

- 原始程式：Fossify Gallery，Copyright © Fossify 的所有貢獻者；更早的版本來自 Simple Mobile Tools（Simple Gallery）。
- 共用程式庫：[Fossify Commons](https://github.com/FossifyOrg/Commons) 7.1.3，放在 `commons/`，Copyright © Fossify 的所有貢獻者。
- 授權：GNU General Public License v3.0（全文見 [LICENSE](LICENSE) 與 [commons/LICENSE](commons/LICENSE)）。阿梓相簿的修改同樣以 GPL-3.0 釋出。

## 阿梓相簿改了哪些地方

| 地方 | 改了什麼 |
|---|---|
| `gradle.properties`、`app/build.gradle.kts` | 套件名稱改成 `com.azucat.gallery`（程式內部的 namespace 仍是 `org.fossify.gallery`，方便合併上游） |
| `app/src/foss/res/`（新增檔案） | App 名稱「阿梓相簿」、圖示（阿梓相簿作者自己畫的插畫，原圖在 `graphics/azu-icon-source.jpg`）、`is_paid_app=true`（不跳評分／捐款視窗）、`azu_repo_url`（關於頁連結） |
| `app/src/foss/AndroidManifest.xml`（新增） | 19 個圖示顏色入口改用 `com.azucat.gallery` 開頭的名稱；看本畫面；查詢手機上能播影片的 App |
| `gradle/libs.versions.toml` | Commons 版本改成 `7.1.3-azu1`（`commons/` 裡的修改版） |
| `commons/`（第 2 個 commit 是原版，之後才是修改） | 把 `com.azucat.` 當成正式版（不跳「假冒版」警告、不跳過 SD 卡授權、不鎖主題顏色）；付費版不顯示關於頁的捐款連結；設定 `azu_repo_url` 後，關於頁的 GitHub、已知問題、邀請、隱私權政策改指向分支版，並隱藏 Fossify 的 Reddit、Telegram、客服信箱；改名時不刪原檔、不蓋掉同名檔 |
| `app/src/main/kotlin/org/fossify/gallery/azu/`（新增） | 看本模式（翻頁模式可雙指放大）、自然排序、搬移／隱藏前的確認、有動畫的雙指縮放欄位數、指定用哪個 App 開影片 |
| 原檔裡標了 `阿梓相簿` 的幾行 | 選單入口、刪除／搬移確認、「跳過回收桶」不記住、隱藏失敗不改資料庫、「僅媒體」記住、影片預設用內建播放器、影片讀檔錯誤時自動重試 |
| `app/src/foss/res/values-zh-rTW/azu_zh_tw_fixes.xml`（新增） | 繁中改成台灣用語、App 名稱 |
| `README.md` 開頭、`gradle.properties` 版本名稱 | 說明這是修改版；版本名稱 `1.14.3-azuN`、versionCode 從 51 開始自己往上加 |
| `PRIVACY.md`（新增） | 阿梓相簿的隱私權說明（關於頁連到這裡） |
| `azu/AzuMarkupView.kt`（新增）、`layout/bottom_editor_draw_actions.xml`、`layout/activity_edit.xml` | 編輯器「畫圖」換成新畫布：手繪、直線、箭頭、方框、圓框（空心／實心）、馬賽克、文字，兩指放大，復原／重做；存檔用原圖尺寸（原本會縮成螢幕大小） |
| `azu/AzuAdjust.kt`、`azu/AzuGeometryView.kt`、`azu/AzuEditorImages.kt`（新增）、`layout/azu_editor_*_actions.xml`、`layout/bottom_editor_primary_actions.xml` | 編輯器新增「調整」（亮度、對比、飽和度、色溫、銳利度、暗角）和「拉直與梯形校正」 |
| `activities/EditActivity.kt` | 接上上面三個工具；有修改時按返回會先問要不要放棄 |
| `azu/AzuCollageActivity.kt`、`layout/azu_activity_collage.xml`（新增）、`menu/cab_media.xml`、`adapters/MediaAdapter.kt`、`foss/AndroidManifest.xml` | 多選 2～20 張圖片後，選單裡的「拼圖」：直向長圖、橫向長圖、格狀 |
| `azu/AzuOriginals.kt`（新增）、`menu/menu_editor.xml`、`menu/menu_viewpager.xml`、`activities/ViewPagerActivity.kt`、`dialogs/SaveAsDialog.kt` | 編輯後「儲存」會保留原圖，可在看圖頁「復原成原始照片」；「儲存副本」自動取不重複的檔名；換模式時把改動接下去，最後存一次 |
| `activities/EditActivity.kt`、`menu/menu_editor.xml` | 編輯器上一步／下一步／重設（整個編輯過程）；讀圖不用快取，避免讀到同名的舊暫存圖 |
| `AndroidManifest.xml`、`activities/EditActivity.kt` | 從別的 App 分享圖片進來直接編輯（另存到相簿）；存檔選項多「儲存並分享」 |
| `azu/AzuUpdates.kt`、`layout/azu_dialog_update.xml`（新增）、`AndroidManifest.xml`（網路權限）、`activities/MainActivity.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml`、`PRIVACY.md` | 每天最多一次到 GitHub 查新版並提示（可勾不再提示、設定可關）；更新後第一次打開顯示這版改了什麼 |
| `activities/MainActivity.kt`、`activities/MediaActivity.kt` | 雙指縮放手勢偵測改在畫面執行緒建立，修正打開時偶爾閃退 |
| `layout/photo_item_grid.xml`、`adapters/MediaAdapter.kt`、`azu/AzuOriginals.kt` | 相簿縮圖左上角標出用本 App 編輯過的照片 |
| `commons/` 的 `AboutActivity.kt`、`compose/screens/AboutScreen.kt`、`helpers/AzuAboutHooks.kt`、`res/drawable/azu_ic_*_outline_vector.xml`、`res/values*/azu_commons.xml`（新增）；`App.kt`、`activities/MainActivity.kt`、`activities/MediaActivity.kt`、`azu/AzuUpdates.kt` | 關於頁多「檢查新版本」（點版本號也會檢查）和「這版更新了什麼」；更新說明按「知道了」才算看過，「顯示全部」模式也會跳出 |
| `azu/AzuEasterEgg.kt`、`easter-egg.json`（新增）、`AndroidManifest.xml`、`commons/` 的 `AboutActivity.kt`、`helpers/AzuAboutHooks.kt`、`PRIVACY.md` | 關於頁連點版本號 7 下的彩蛋：從 GitHub 上的清單隨機挑一張圖床的圖、GIF 或影片全螢幕顯示（原本是顯示「Hello」）；單點版本號不再檢查新版本。**12/05 先拿掉**：連點 7 下沒有反應，`AzuEasterEgg.kt` 已刪（怎麼恢復見決策紀錄） |
| `commons/` 的 `BaseSimpleActivity.kt`、`EdgeToEdgeActivity.kt` | 選單圖示上色前先 `mutate()`，修正打開編輯器後看圖頁圖示變灰 |
| `azu/AzuScrollZoom.kt`（新增）、`azu/ComicReaderActivity.kt` | 看本「捲動模式」雙指放大、點兩下放大／還原 |
| `azu/AzuOriginals.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml` | 設定裡「清除編輯時保留的原圖」 |
| `extensions/Activity.kt`、`interfaces/MediumDao.kt` | 回收桶已有同名舊檔時，先把舊檔改名成「名稱(1)」，不再被新刪的檔案蓋掉 |
| `commons/` 的 `CustomizationActivity.kt` | 自訂外觀不顯示「圖示顏色」、不改圖示、不跳圖示警告 |
| `azu/AzuUpdates.kt`、`PRIVACY.md` | 打開 App 最多每小時查一次新版（原本每天一次）；同一版按「稍後」一天內不再提醒 |
| `activities/EditActivity.kt` | 換模式時背景處理改動的那一下不接受觸控 |
| `azu/ComicReaderActivity.kt` | 看本「捲動模式」先量好每頁寬高，往回捲不跳頁；記住看到那一頁的哪裡；轉橫向留在原位；單張超長的圖縮小載入，避免超過系統上限閃退 |
| `activities/EditActivity.kt` | 「篩選／調整」存檔和分享時圖片讀不到只提示、不閃退 |
| `azu/AzuOriginals.kt`、`App.kt`、`activities/EditActivity.kt` | 保留的原圖在照片改名、搬移、回收桶還原後接得回來；照片不見 30 天才清掉；縮圖查「編輯過」改查記憶體 |
| `azu/AzuMarkupView.kt`、`azu/AzuGeometryView.kt` | 有透明背景的圖編輯後保留透明 |
| `azu/AzuStripView.kt`（新增）、`azu/ComicReaderActivity.kt` | 看本「捲動模式」單張超長的圖分段載入，不用縮小 |
| `activities/ViewPagerActivity.kt` | 看圖頁改名後重新判斷「復原成原始照片」 |
| `azu/AzuSearch.kt`（新增）、`activities/SearchActivity.kt`、`activities/MediaActivity.kt` | 搜尋可以用多個關鍵字、資料夾名稱、日期、類型；打字很快時只採用最後一次的結果；找不到時顯示可以怎麼搜 |
| `activities/ViewPagerActivity.kt` | 投影片開始、停止時顯示說明 |
| `azu/AzuOriginals.kt`、`activities/MediaActivity.kt` | 載入資料夾時把改名、搬過來的「編輯過」照片的紀錄接上 |
| `azu/AzuEditorImages.kt`、`activities/EditActivity.kt` | 超過約 4000 萬像素的照片，畫圖、拉直前提示會縮小 |
| `activities/EditActivity.kt` | Android 10 以下從相簿開編輯器時，「儲存」改成存回原檔並保留原圖（原本存成「檔名_1」，已有同名檔會被蓋掉）；工具列最上面兩排的顏色跟著主題（淺色主題原本是白字白底） |
| `AndroidManifest.xml` | 系統「選擇編輯工具」視窗裡，編輯器的名稱從「基礎編輯工具」改成 App 名稱 |
| `azu/ComicReaderActivity.kt` | 看本模式的頁碼標籤改成整個往上移，不再把背景拉到導覽列底下 |
| `res/values/azu_styles.xml`、`res/layout/azu_editor_adjust_actions.xml` | 畫圖工具和「調整」選項縮窄，360dp 寬的手機一排放得下 |
| `commons/…/asynctasks/CopyMoveTask.kt`、`commons/…/extensions/Activity-sdk30.kt`、`commons/…/extensions/Context-storage.kt`（`azuNewFileOutputStreamSync`）、`extensions/Activity.kt` | 複製、搬移、從回收桶還原：先關檔再把日期改回原本的；Android 11 以上只給「僅媒體」權限時，新檔先直接建立（這樣才有權改日期），不行再走原本的方式 |
| `commons/…/activities/BaseSimpleActivity.kt` | 不允許通知也能複製、搬移（原本會被擋下來） |
| `azu/ComicReaderActivity.kt`、`layout/azu_activity_comic_reader.xml`、`drawable/azu_comic_pill.xml`（新增） | 看本模式下方工具列：拖曳跳頁（「右翻左」時方向相反）、「⋮」選單（音量鍵翻頁、螢幕保持恆亮、上一本／下一本）；看到最後一頁顯示「下一本」；工具列讓開系統手勢區 |
| `azu/AzuLastViewed.kt`（新增）、`activities/ViewPagerActivity.kt`、`activities/MediaActivity.kt` | 從看圖頁返回相簿時，捲到最後看的那一張（還在畫面上就不動） |
| `azu/AzuShareClean.kt`、`azu/AzuPrefs.kt`（新增）、`extensions/Activity.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml`、`PRIVACY.md` | 分享照片時先去掉位置資訊（分享的是暫存的複本，原檔不動；設定可以關） |
| `activities/MediaActivity.kt`、`menu/menu_media.xml` | 資料夾選單「只看最愛」 |
| `azu/AzuPrefs.kt`、`activities/MainActivity.kt`、`azu/AzuOriginals.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml` | 回收桶保留天數可以改（原本固定 30 天）；編輯時保留的原圖跟著同樣的天數（最少 30 天） |
| `azu/AzuMotionPhoto.kt`（新增）、`activities/ViewPagerActivity.kt`、`menu/menu_viewpager.xml` | 動態相片：認出 JPG 後面接的影片，看圖頁多一顆播放鍵（影片另存暫存檔用內建播放器開） |
| `azu/AzuTags.kt`（新增）、`azu/AzuSearch.kt`、`extensions/Context.kt`（`updateDBMediaPath`）、`activities/SearchActivity.kt`、`activities/MainActivity.kt`、`activities/MediaActivity.kt`、`activities/ViewPagerActivity.kt`、`adapters/MediaAdapter.kt`、`menu/*.xml`、`PRIVACY.md` | 標籤：加／拿掉的對話框、所有標籤的清單、搜尋可以用標籤找；改名、搬移時標籤跟著走 |
| `commons/…/views/RenamePatternTab.kt`、`commons/…/views/RenameSimpleTab.kt`、`commons/…/extensions/Activity.kt`、`commons/…/extensions/Context-storage.kt`（`azuDeleteStaleFromMediaStore`） | 批次重新命名：同一批不重複使用剛空出來的檔名、檔名已經符合格式的不動；改名後清系統媒體庫的舊紀錄前，先確認那個路徑現在沒有檔案（原本連續用同一個格式改名會讓照片被系統刪掉） |
| `adapters/DirectoryAdapter.kt` | 回收桶跟別的資料夾一起選再刪除時，不清空回收桶（原本剛丟進去的可能跟著被永久刪除） |
| `res/values/azu_dimens.xml`、`res/values-w360dp/azu_dimens.xml`（新增）、`res/values/azu_styles.xml`、`azu/ComicReaderActivity.kt` | 畫面不到 360dp 寬時畫圖工具縮小；畫面窄或字體調大時，看本模式的「模式：翻頁」縮成「翻頁」 |
| `app/src/foss/res/values-zh-rTW/azu_zh_tw_fixes.xml` | 手機沒有選擇資料夾用的系統程式時的提示，補上該怎麼做 |
| `azu/AzuFolderRename.kt`（新增）、`adapters/DirectoryAdapter.kt`、`interfaces/FavoritesDao.kt`、`azu/AzuTags.kt`、`azu/ComicReaderActivity.kt` | 資料夾改名後，裡面照片的「我的最愛」、標籤、看本看到第幾頁接到新路徑（原本最愛會全部掉） |
| `azu/AzuShareClean.kt`、`azu/AzuMotionPhoto.kt`、`activities/ViewPagerActivity.kt` | 一次分享很多張時先提示「正在準備」；分享用的暫存複本總量超過 300 MB 從最舊的清；動態相片讀不出影片時收起播放鍵 |
| `azu/AzuRefreshRate.kt`（新增）、`activities/SimpleActivity.kt`、`azu/AzuPrefs.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml` | 每個畫面回到前景時，要求螢幕用同解析度裡最高的更新率（影片播放畫面除外；設定可以關） |
| `azu/ComicReaderActivity.kt` | 看本翻頁模式預先載入下一頁 |
| `activities/MediaActivity.kt` | 相簿格狀畫面多留兩排捲出去的格子不回收 |
| `app/build.gradle.kts`、`azu-build.ps1` | 安裝檔預設只放 arm64-v8a、armeabi-v7a 的原生程式庫（原本還有 x86、x86_64）；`azu-build.ps1 -Emulator` 另外編一份多放 x86_64 的給舊版模擬器測試 |
| `azu/AzuTempFiles.kt`（新增）、`App.kt` | 開 App 時清掉殘留的暫存檔（編輯步驟、分享用的複本等） |
| `azu/ComicReaderActivity.kt` | 看本模式捲出畫面的頁只多留一頁在記憶體 |
| `commons/…/dialogs/RenameItemsDialog.kt`、`adapters/DirectoryAdapter.kt`、`azu/AzuFolderRename.kt` | 一次改多個資料夾名稱：最愛、標籤、看本進度接到新路徑；修掉新名字已存在時對話框卡住、資料夾名有「.」時字加錯位置；資料夾改名後保留釘選、上鎖、封面、排序等設定 |
| `azu/AzuBookArchive.kt`（新增）、`azu/ComicReaderActivity.kt`、`layout/azu_activity_comic_reader.xml`、`foss/AndroidManifest.xml`（別名 `com.azucat.gallery.OpenBook`）、`menu/menu_main.xml`、`activities/MainActivity.kt`、`azu/AzuTempFiles.kt` | 直接看 zip／cbz 漫畫檔（解到 App 的暫存區再用看本模式開） |
| `azu/AzuReport.kt`（新增）、`App.kt`、`azu/AzuUpdates.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml`、`commons/…/helpers/AzuAboutHooks.kt`、`commons/…/compose/screens/AboutScreen.kt`、`commons/…/activities/AboutActivity.kt` | 「關於」頁和設定裡的「回報問題」（內容可以先看、先改，按「傳送」才開瀏覽器到預先填好的 Google 表單，在表單上按「提交」才送出）；閃退時把錯誤訊息存在 App 自己的資料夾（不連網），下次打開問一次要不要傳給開發者（預設不傳） |
| `azu/AzuAi.kt`（新增）、`azu/AzuSearch.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml`、`activities/MainActivity.kt`、`app/build.gradle.kts`、`app/proguard-rules.pro`、`azu-build.ps1` | AI 看圖搜尋（實驗功能，預設關閉）：手機上跑的看圖模型 + 詞彙表；`-PAZU_AI=false`（`azu-build.ps1 -NoAi`）可以編不帶 AI 的安裝檔 |
| `app/src/azuAi/assets/azu_ai/`（新增）、`tools/azu-ai/`（新增） | AI 看圖搜尋的模型（TinyCLIP ViT-8M/16 的圖片部分，Microsoft，MIT 授權，轉成 TFLite）和詞彙表，以及它們的原始檔、產生方式。執行程式庫是 LiteRT 1.4.2（Google，Apache-2.0）。授權聲明在 `azu_ai/NOTICE.txt` |
| `azu/AzuBookArchive.kt`、`app/build.gradle.kts`、`foss/AndroidManifest.xml`、`activities/MainActivity.kt` | 漫畫檔多支援 rar／cbr、7z／cb7：用 libarchive（`me.zhanghai.android.libarchive:library` 1.1.6，Apache-2.0；裡面的 libarchive 是 BSD 授權）從頭讀到尾解出圖片；看開頭的位元組判斷格式（副檔名寫錯也開得了）；有密碼、分卷壓縮會提示 |
| `azu/AzuRecentBooks.kt`（新增）、`azu/ComicReaderActivity.kt`、`activities/MainActivity.kt`、`azu/AzuFolderRename.kt` | 「打開漫畫檔」先列出最近看過的 30 本和看到第幾頁；選檔畫面選的檔保留讀取權限，下次可以直接從清單開；上鎖、隱藏的資料夾不列出；資料夾改名時清單跟著改 |
| `azu/AzuLocationStrip.kt`（新增）、`azu/AzuShareClean.kt` | 分享時去掉位置資訊多支援 HEIC／HEIF／AVIF、DNG 照片和 MP4／MOV／M4V／3GP 影片：在複本上直接把位置欄位抹掉（不重新編碼） |
| `azu/AzuAi.kt`、`azu/AzuSearch.kt`、`app/src/azuAi/assets/azu_ai/`（`text.tflite`、`azu_ai_text.bin`、`azu_ai_merges.txt`、`azu_ai_zh_en.tsv` 新增）、`tools/azu-ai/` | AI 看圖搜尋可以打任意描述：TinyCLIP 的文字部分（MIT）在手機上算，斷詞用 OpenAI CLIP 的合併表（MIT）；中文描述用小字典拼成英文。詞彙表加「也算」（搜「人」時滑雪、網球也算）和個別門檻（小孩） |
| `azu/AzuMarkupView.kt`、`activities/EditActivity.kt`、`values*/azu_draw_strings.xml`（新增） | 畫圖工具改成開關式：再點一次正在用的工具就關掉，關著時單指移動、兩指縮放；開著時兩指照樣縮放不畫線。拖粗細滑桿時畫面中央顯示實際大小的圓點 |

| `App.kt`、`activities/SettingsActivity.kt`、`activities/EditActivity.kt`、`extensions/Activity.kt`、`azu/AzuShareClean.kt`、`azu/AzuKeepDates.kt`（新增） | 不改照片原本的日期：編輯存檔（覆蓋或副本）、調整尺寸另存、分享去位置的複本都用原檔的修改時間；PNG 等格式旋轉後把 EXIF 寫回去；記憶卡等走 SAF 的資料夾改用 SAF 寫 EXIF、把媒體庫日期改回去；隨身碟照片丟回收桶保留原時間；「保留修改時間」一律開著，設定裡不再顯示 |
| `azu/AzuVirtualFolders.kt`（新增）、`helpers/MediaFetcher.kt`、`asynctasks/GetMediaAsynctask.kt`、`extensions/Context.kt`、`models/Directory.kt`、`activities/MainActivity.kt`、`activities/MediaActivity.kt`、`activities/ViewPagerActivity.kt`、`adapters/DirectoryAdapter.kt`、`activities/EditActivity.kt`、`activities/SettingsActivity.kt`、`layout/activity_settings.xml`、`azu/AzuSearch.kt` | 資料夾清單多兩個虛擬資料夾：「最近編輯」（編輯器存過的照片，編輯時間另外記在 App 裡，照片日期不動）、「去年今天」（往年同一天拍的，設定裡可以關）；搜尋可以打這兩個詞 |
| `azu/AzuAdjust.kt`、`activities/EditActivity.kt`、`layout/azu_editor_adjust_actions.xml` | 編輯器「調整」多一顆「自動」：看直方圖算亮度、對比、飽和度、色溫，再點一次退回 |
| `azu/AzuTidyActivity.kt`（新增）、`menu/menu_main.xml`、`activities/MainActivity.kt`、`foss/AndroidManifest.xml`、`extensions/Activity.kt` | 主畫面選單「整理」：相似照片清理（縮圖明暗特徵比對連拍、重複的檔）、截圖整理（超過 30 天的先勾）；一律丟進回收桶，回收桶關著時不讓刪 |
| `azu/AzuQuickEdit.kt`（新增）、`activities/EditActivity.kt`、`menu/menu_editor.xml` | 編輯器「傳送」鍵：另存一張（原圖不動、日期照抄）、不跳存檔選項和另存對話框，存好直接跳分享選單；編輯器的分享也照設定去掉位置（走 `azu/AzuShareClean.kt`）；記住上次用的工具（只存在這台手機） |

| `fragments/PhotoFragment.kt`、`fragments/ViewPagerFragment.kt`、`layout/activity_medium.xml`、`views/AzuViewPager.kt`（新增） | 看圖手勢：雙擊放大到剛好塞進畫面的 2.5 倍（長截圖改成填滿寬度）；最大倍率依照片大小算；中高密度螢幕放大後的分塊圖跟螢幕一樣清楚；兩根手指碰過的那次手勢不換張；往下滑關閉每次按下重新判斷 |
| `commons/` 的 `dialogs/RenameDialog.kt`、`views/RenamePatternTab.kt`、`views/RenameSimpleTab.kt`、`adapters/RenameAdapter.kt`、`interfaces/RenameTab.kt`、`helpers/AzuRenameHooks.kt`（新增）、`layout/dialog_rename.xml`；`App.kt` | 一次改多個檔名：下面即時預覽前 20 個（不變、略過、太長都標出來），一排按鈕插入日期、原檔名、流水號、資料夾、寬x高、標籤；格式錯誤時「確定」變淡按不了；改好的檔案標籤、我的最愛跟著走 |
| `azu/AzuMainSearch.kt`（新增）、`activities/MainActivity.kt`、`layout/activity_main.xml` | 主畫面搜尋框直接列出符合的檔案（前 30 個）和「看全部」；空白時列常用條件和常用標籤；修掉搜尋資料夾找不到後來才出現的資料夾 |
| `azu/AzuFolderSections.kt`（新增）、`adapters/DirectoryAdapter.kt`、`activities/MainActivity.kt`、`menu/menu_main.xml` | 主畫面「⋮」→「資料夾分區」：不分（預設）／照類型（釘選與特殊、相機與截圖、App 存的、其他）／照儲存位置；標題點一下收合；搜尋、拖曳排序時不分區 |
| `layout/bottom_actions.xml`、`dialogs/ManageBottomActionsDialog.kt`、`azu/AzuSelectionShareBar.kt`、`azu/AzuVirtualFolders.kt`、`azu/AzuTags.kt`、`helpers/MediaFetcher.kt`、`drawable/ic_azu_tag_vector.xml`（新增，Material Icons，Apache-2.0） | 標籤拿出來：看圖頁下排「標籤」鈕、多選時分享條旁的標籤鈕、資料夾清單的「標籤」虛擬資料夾（點進去列出每個標籤）；標籤匯出成 JSON 到「下載」、從檔案匯入（只加不刪） |
| `azu/AzuStatsActivity.kt`（新增）、`foss/AndroidManifest.xml`、`menu/menu_main.xml` | 主畫面「⋮」→「統計」：總數、佔用空間、影片長度、每年幾張、檔案格式、照片最多的資料夾、常用標籤；上鎖、隱藏、排除的資料夾不算 |
| `.github/dependabot.yml`（刪除） | 避免自動開一堆更新請求 |
| `commons/` 的 `views/MyRecyclerView.kt`；`azu/AzuSelectionShareBar.kt`、`res/values*/azu_multiselect.xml`（新增）、`adapters/MediaAdapter.kt` | 拖曳多選：手指停在上下緣也一路選、拖出清單外照樣捲、感應區扣掉留白、不被下拉重新整理搶走；多選時畫面下方「分享 N 項」按鈕 |
| `azu/AzuSafeWrite.kt`（新增）、`activities/EditActivity.kt`、`activities/ViewPagerActivity.kt`、`extensions/Activity.kt`、`adapters/MediaAdapter.kt`、`dialogs/ResizeMultipleImagesDialog.kt`、`azu/AzuKeepDates.kt`、`azu/AzuTempFiles.kt`、`azu/AzuUpdates.kt`、`commons/` 的 `CopyMoveTask.kt`、`BaseSimpleActivity.kt`、`FileConflictDialog.kt` | 存檔更安全：編輯、旋轉、調整尺寸、復原先寫暫存檔、確認打得開才換上原檔；HEIC、GIF、會動的圖等只能另存 .jpg；搬移、複製拿掉「覆蓋」；測試版第一次打開提醒先備份 |

## 怎麼編譯

在 `D:\相簿App` 用 PowerShell 執行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\azu-build.ps1
```

加上 `-Debug` 是測試版。`-ExecutionPolicy Bypass` 只對這一次執行有效，不會改系統設定。腳本說明寫在檔案開頭。
