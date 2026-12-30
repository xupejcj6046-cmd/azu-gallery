# 阿梓相簿

阿梓系列：阿梓相簿・[阿梓音樂](https://github.com/xupejcj6046-cmd/azu-music)・[阿梓看圖](https://github.com/xupejcj6046-cmd/oculante)・[梓喵圖床](https://azu-cat.com/)・[全部作品](https://azu-cat.com/apps)

**看圖、看漫畫、找梗圖都在手機本機完成，不跳廣告，改自 Fossify Gallery。**

查新版、回報問題與選用的圖床功能會連網，詳見 [隱私權說明](PRIVACY.md)。

阿梓相簿（以前叫 Azu 相簿）是 [Fossify Gallery](https://github.com/FossifyOrg/Gallery) 的修改版，**不是 Fossify 官方版本**，也跟 Fossify 團隊沒有關係。

<div align="center">
<img alt="資料夾清單" src="docs/screenshots/1_main.jpg" width="19%">
<img alt="看照片" src="docs/screenshots/2_viewer.jpg" width="19%">
<img alt="看本模式" src="docs/screenshots/3_book.jpg" width="19%">
<img alt="搜尋圖片上的字" src="docs/screenshots/4_search.jpg" width="19%">
<img alt="編輯器的調整" src="docs/screenshots/5_edit.jpg" width="19%">
</div>

（截圖是在模擬器上用程式產生的測試圖片截的。）

## 功能一覽

### 看圖
- **不跳視窗**：沒有評分、捐款視窗；選「僅媒體」後不會一直要所有檔案權限。
- **高更新率**：螢幕支援 90／120 Hz 的手機會用最高的更新率，滑起來比較順（可以在設定關掉）。
- **最近編輯、去年今天**：資料夾清單多兩個虛擬資料夾，一個放編輯過的照片，一個放往年同一天拍的照片。
- **回到剛看的那張**：從看圖頁返回，相簿會停在剛看的那張；動態相片多一顆播放鍵。
- **台灣用語的繁體中文**：畫面文字都改成台灣用語。
- **統計**：主畫面選單看總張數、佔用空間、每年拍幾張、照片最多的資料夾、常用標籤。

### 看本
- **把資料夾當成一本書**：可以捲動（條漫）或翻頁（右翻左、左翻右），每個資料夾記住看到第幾頁。
- **直接看漫畫壓縮檔**：zip／cbz、rar／cbr、7z／cb7 不用解壓縮就能看，同一個資料夾裡可以接著看下一本。
- **用音量鍵翻頁**、看到最後一頁可以直接接下一個資料夾。
- **漫畫壓縮檔有封面**：主畫面多一格「漫畫檔」，依資料夾分組列出每本的封面；資料夾裡有壓縮檔時，照片上方多一條封面橫列，點了直接看。裡面確定沒有圖片的壓縮檔（例如備份檔）不會列出來；壞掉、有密碼、分卷壓縮的照樣列出、顯示書本圖示，點了會說明為什麼打不開。
- **頁面總覽**：看本時點頁碼，所有頁面變成小圖，點一下就跳過去。
- **自訂封面**：看到喜歡的那頁可以「設為封面」，也能「恢復預設封面」；封面只存在 App 裡，原檔不會動。「最近看過」每一本也都有封面。
- **長按頁面**：看本時長按一頁，可以「設為封面」（會先問一句）、「分享這頁」、「儲存這頁」（壓縮檔的書，存到「圖片／阿梓相簿」）。在「最近看過」長按一本可以換封面、恢復預設封面或從清單移除。

### 搜尋
- **多個關鍵字一起搜**：檔名、資料夾名稱、日期（2026-11、昨天、上個月）、類型（影片、截圖、編輯過、最愛）都可以打。
- **搜尋圖片上的字（實驗功能，預設關閉）**：手機自己把照片上的字讀一遍，之後打圖上的字就找得到梗圖、截圖、漫畫。繁體、簡體互通。
- **AI 看圖搜尋（實驗功能，預設關閉）**：打「貓」「海邊」「收據」或一句描述，找內容符合的照片。
- **標出怎麼找到的**：靠圖上的字或 AI 看圖找到的結果，縮圖左下角會標「圖上的字」「AI 看圖」；字在圖上佔比較多的排前面。

### 標籤
- **自己幫照片加標籤**：長按多選可以一次加；搜尋打標籤名稱或「#標籤」就找得到。
- **標籤跟著照片走**：照片被別的 App 搬走或改名，標籤會跟過去；標籤只存在 App 裡，不改照片檔案。

### 編輯
- **畫圖、標註**：手繪、箭頭、方框、馬賽克、文字，可以上一步、下一步。
- **調整**：亮度、對比、飽和度、色溫、銳利度、暗角，還有一鍵「自動」；也能拉直和做梯形校正。
- **拼圖**：多選 2～20 張拼成直向長圖、橫向長圖或格狀。
- **保留原圖**：編輯後存檔會留一份原圖，隨時能「復原成原始照片」；也可以存成副本，或存好直接分享。

### 整理
- **批次改名**：多選照片或資料夾後改名，可以尋找取代（取代成空白就是刪字）、前後加字、加流水號（自訂起始號碼、補零，照名稱、拍攝日期或修改日期排）。
- **改之前先看「舊名 → 新名」**：撞名、空白名字、不能用的字元會先擋下來；兩個檔互換名字也沒問題。
- **改名不改日期、紀錄跟著走**：拍攝日期和修改時間不變；我的最愛、標籤、看本進度都跟到新名字；改到一半被關掉，下次打開會自動修好。

### 上傳到圖床
- **一鍵連結 azu-cat 帳號**：設定 → 圖床上傳 →「連結 azu-cat 帳號」，在瀏覽器登入並按「允許」，回到相簿後金鑰會自動存好，不用複製貼上。如果沒有自動回來，按網頁上的「回到阿梓相簿」。不想連結的話，也可以在「進階」手動貼上「上傳金鑰」（`azk_` 開頭，到圖床「我的檔案」產生）。已連結可以「取消連結」（網站上那把一起作廢）或「重新連結」。
- **一鍵或多選上傳到 [azu-cat.com](https://azu-cat.com)**：看圖時「更多」→「上傳到圖床」，或多選後一起傳；傳完自動複製圖片網址（可以改成巴哈語法，影片一律複製檔案頁網址）。
- **先拿掉個人資料再傳**：JPG、PNG、WebP 拿掉位置、相機和鏡頭序號、擁有者名字、小縮圖；留下拍攝時間、相機型號、轉向。去不掉位置的檔不傳（例如帶 GPS 軌跡的行車紀錄器、Sony 影片）。動態照片只傳照片、截掉後面的影片。原檔不動、日期不變。
- **背景排隊、照圖床的規矩走**：每 15 分鐘最多 20 個、每天 200 個／2 GB（網頁和金鑰合計），超過就自動等、隔天接著傳；斷網、App 被關、重開機都會接著傳。手機網路下要傳影片會先問一次。
- **金鑰加密存在這支手機**：不會被備份或換機帶走，存好後只顯示前 8 碼。

### 安全
- **不改照片原本的日期**：編輯、旋轉、調整尺寸、從回收桶還原，都會保留原本的拍攝日期。從回收桶還原時，修改時間也不變；編輯、旋轉、調整尺寸並蓋過原檔時，修改時間只往後 1 秒，讓 Google 相簿這類 App 知道照片換過。
- **存檔先寫好再換上**：編輯、旋轉都先寫暫存檔、確認打得開才換掉原檔；中途被關掉，下次打開會自動修好。
- **降低刪錯**：一次刪或搬 10 張以上一定確認；「跳過回收桶」不會被記住；回收桶保留天數可以改（7～90 天，或不自動清除）。
- **分享時去掉位置資訊**：分享照片和影片時，預設會先去掉拍攝地點（做一份複本，原檔不動）。
- **上鎖資料夾**：可以用圖形、PIN 或指紋鎖住資料夾或整個 App（原版就有的功能）。
- **全部在手機裡完成**：讀字和 AI 看圖都不連網，照片和讀到的字都不會傳出去，詳見 [PRIVACY.md](PRIVACY.md)。

## 已知問題與限制

每次發版會跟 Release 說明一起更新。目前是 **1.14.3-azu27**。

- **很大的漫畫壓縮檔可能沒有封面**：做封面時一本最多讀 10 秒或 200 MB；很大的「固實壓縮」7z／rar 會超過，先顯示書本圖示，看過一次或「設為封面」後就有。太慢的隔天會再試一次。
- **「漫畫檔」需要全部檔案存取權**：沒開的話主畫面不會出現「漫畫檔」，資料夾上方也沒有封面橫列（看本本身不受影響）。
- **自訂封面跟不上別的 App 改名**：壓縮檔在相簿裡改名會跟著走；被別的 App 改名、搬走，或在相簿裡「搬移」整個資料夾時，壓縮檔的自訂封面會回到預設。
- **批次改名的速度**：一個檔約 0.15 秒（模擬器 5000 張互換名字約 12 分鐘），改的時候不要關掉相簿；真的被關掉，下次打開會把停在暫時名字（`azu_rename_…`）的檔改好，最愛、標籤跟著走。

- **圖床上傳的限制**：HEIC／HEIF、MOV、MKV 圖床不收，會直接擋下；AVIF 和影片只拿掉位置，相機序號等沒拿掉。「傳過了」是用檔案位置、大小和修改時間認的，檔案被編輯過會當成新的再傳一次。大批上傳的「預計時間」只算 15 分鐘 20 個的節奏，超過每天額度要再多等幾天。
- **一鍵連結的流程**：瀏覽器停在「回到阿梓相簿」頁（例如網站用的瀏覽器不是 Chrome 系，或 2 秒內沒開成相簿）時，按那個按鈕就會回到相簿完成連結。手動貼金鑰在「進階」裡。
- **圖床上傳「待確認」**：上傳到一半斷線、App 被關或手機重開，如果檔案已經整個送出去，App 不知道圖床有沒有收下，會標成「待確認」不自動重傳（避免傳兩次），請到圖床的「我的檔案」看有沒有。
- **讀字認不出的字**：斜體、藝術字、沿著圓圈排的字可能讀不到；日文偶爾會把小「っ」讀成「つ」、「エ」讀成「工」。
- **AI 看圖是照意思找**：可能找到圖上沒有那個字、但意思相近的圖。例如搜「Driver」會找到貓開車的梗圖。
- **依日期分組時的排序**：「分組方式」選了日期時，完整搜尋頁的排序只在同一組（同一天）裡排。
- **Android 8～10 的回收桶還原**：相簿會顯示原本的日期，但檔案本身的修改時間會變成還原那天。這是系統不准 App 改，不是 App 的問題。
- **回收桶裡的舊副本**：1.14.3-azu22 以前還原過的照片，回收桶的私有資料夾裡可能還留著舊副本，不會自動清；在回收桶按「清空」就會清掉。
- **背景讀字比較吃記憶體**：讀字時平均約 270 MB、最高約 300 MB，讀完幾秒就放掉；第一次讀完要一段時間，App 關著時只在充電時繼續讀。
- **標籤不會跟著換手機**：標籤存在 App 自己的資料裡，移除 App 或換手機就不會留著。
- **Intel 處理器的裝置**：安裝檔只放 ARM 的程式庫，Intel 裝置要靠系統轉譯。在電腦的 Android 模擬器上打開「搜尋圖片上的字」會閃退（系統轉譯不支援），一般 ARM 手機沒有這個問題。
- **只在少數裝置上實測過**：真機只有 realme 14x（Android 16）和 Fire 平板（Android 9）；1.14.3-azu27 另外在 Android 8、14 模擬器上測過，之前的版本也測過 Android 11、17 模擬器。兩台真機都沒有記憶卡，記憶卡那條路只在模擬器試過；realme 上的「只允許部分相片」沒有試。各品牌改過的系統可能有沒遇到的問題，遇到請回報。
- **編輯、旋轉、調整尺寸後修改時間會多 1 秒**：蓋過原檔時故意把修改時間往後 1 秒，Google 相簿這類 App 才會換成新圖；拍攝日期和排序位置不變。
- **記憶卡上的照片，存檔後偶爾會說「還確認不了這張有沒有存好」**：這時先不要再存同一張，過一兩分鐘再試，相簿會自己確認完再放行；急的話用「另存」存成另一個檔。這段時間把那張照片搬走、改名或丟回收桶，它的日期可能補不回來。記憶卡資料夾的授權被收回時，那張只能另存，重新授權後就好了。
- **Android 8～10 資料夾改名後，媒體庫會留下舊路徑的紀錄**：系統媒體庫只改資料夾自己那一筆，裡面照片的紀錄留在舊路徑（檔案已經不在那裡），新路徑另外多一份。照片本身和拍攝日期不受影響，Android 11 以上沒有這個問題。只在 Android 9 平板上出現過。
- **「拍攝日期」分組把照片放錯天**：從別處複製、下載來的照片（檔案時間跟拍攝時間差很多）可能這樣，手機自己拍的不會。Android 9 會差一天，Android 16 會放到檔案修改的那一天。選起來按「⋮」→「修復拍攝日期」就會回到對的那一天。
- **影片長度在很窄的格子裡還是可能被截掉**：超長的影片、系統字體調大、欄位又很窄時，長度可能放不下。
- **手機開 7 欄又開著「顯示檔名」時，檔名會蓋住影片長度**：檔名最多 3 行，會蓋到格子上方的長度；關掉顯示檔名就完整。realme 上看到的。
- **讀不到長度的影片顯示 0:00**。
- **副檔名是 .heic、內容其實不是 HEIC 的檔案**：按編輯會先進相簿的編輯器，再跳出讀不了的說明。
- **裁成 1:1（或其他比例）之後，下一張進編輯是停在裁切工具、框還是那個比例**：這時直接選濾鏡，存出來也會被裁。預覽看得到裁過的樣子；不想裁的話先點「自由」。原圖有備份，可以在照片選單「復原成原始照片」。
- **排序的小毛病**：照名稱排序時是 1、10、11、2…（勾「以實際值來排序數字部分」就會是 1、2、3…）；照「最後修改」排序時，修改時間一樣的檔案順序不固定。
- **旋轉存檔後，詳細資料的解析度寬高沒有對調**（照片本身是轉好的）。
- **檔名有壞掉的字（不是正常文字編碼）的檔案或資料夾**：測試用的版本遇到會閃退；正式簽章版照理不會，但還沒實際試過。
- **裝過 1.14.3-azu27-test1 測試版的手機**：不會跳出 1.14.3-azu27 的更新提醒，要自己到 Releases 頁下載；下一版起會照常提醒。

### 已修正（1.14.3-azu27）
- **上鎖的資料夾**：別的 App 不能再跳過密碼，直接打開裡面的照片。
- **相似照片整理把漫畫當成連拍**：漫畫 App 的資料夾不再列進來；沒有拍攝時間的照片不會被預先勾選。
- **分享去掉位置有兩個地方漏掉**：看圖頁的分享、看圖頁的「複製到剪貼簿」，現在也會去掉。
- **拍攝日期**：編輯、旋轉、調整尺寸、複製、搬移、回收桶還原之後都保持原本的值（包括 Android 9 覆蓋原檔後，別的相簿 App 顯示差 8 小時）。
- **存到一半 App 被關掉**：下次打開會自己接著處理；分不出哪一份才是對的時候，兩份都留著，不會自己刪。
- **覆蓋原檔後停在別張**：存完會回到剛編輯的那一張。
- **統計的「每年幾張」數字不對、點年份連檔名有那個年份的也列進來**：改用拍攝日期算，點年份只列那一年拍的。標籤頁的日期標題不再出現「未知的」。
- **不會放進回收桶的刪除，問句沒講清楚**：勾了「略過回收桶」、回收桶關閉、在回收桶裡刪除、刪資料夾時，問句會講明是永久刪除、救不回來。
- **回收桶跟我的最愛一起選按刪除，會直接清空回收桶**：現在回收桶只有單獨選才會清空（會先問）。
- **窄螢幕**：批次改名的「取消」被切掉、「用格式改名」看不到；影片長度被截成「00...」，改成 0:42、1:05 這種短寫法，放不下時先縮字。
- **壞掉的圖按編輯，進到空白的編輯頁**：現在跳中文說明。打不開的漫畫檔，說明原本被切成兩行，改成對話框。
- **Android 9 平板上，HEIC 按編輯跳到別的 App**：沒進系統媒體庫的 HEIC 現在也會進相簿自己的編輯器。
- 看本模式進去後第一次按翻頁鍵沒反應；編輯畫面的濾鏡按鈕，讀螢幕的語音念成「篩選」。

### 已修正（1.14.3-azu26）
- **編輯後按「覆蓋原檔」，回到相簿看到的還是編輯前的圖**，有些手機上其他 App 也讀到舊檔。現在把新內容寫進同一個檔；存到一半 App 被關掉，下次打開會自動補完。
- **在看圖頁旋轉 JPG 後儲存，Google 相簿這類 App 會找不到那張照片**：存好後會請系統重新登記。
- **中文系統的日期顯示成「1 5月 2019」**：改成「2019年5月1日」，設定的日期格式也多了這個選項。
- **回收桶**：空的時候原本寫「未發現符合篩選條件的媒體檔案」，改成「回收桶是空的」；回收桶裡的照片不再出現編輯、旋轉、調整尺寸、設為桌布、建立捷徑。
- **照片詳細資料的相機欄出現「null」**（照片只有廠牌、沒有型號時）。
- **在別的時區拍的照片，編輯存檔後拍攝時間被換成手機現在的時區。**

### 已修正（1.14.3-azu23）
- **Android 11 以上改檔名，偶爾會讓照片變成 0 位元組（內容不見）**：這是原版 Fossify 改名做法（先建一個空白暫存檔、再把照片改名蓋上去）在 Android 11 以上的問題，模擬器一次改 5000 張會出現 1～2 張。現在 Android 11 以上直接改名，不再建空白檔；同樣測試改 5000 張、改完再中途砍掉重開，都沒有任何一張變空或不見。之前用相簿改過名字的照片，如果有打不開、大小是 0 的，就是這個原因（備份裡的原檔不受影響）。
- 一次改上千張時，相簿會被系統結束（媒體庫的變動通知太多）；改名時會先暫停那個監聽。

### 已修正（1.14.3-azu22）
- 從回收桶還原後，回收桶裡那份沒刪、越積越多。
- 整個資料夾被別的 App 刪掉後，讀字和 AI 看圖的「已讀張數」不會減少。
- 搜「火鍋」這類詞時，滿版小字的遊戲截圖跟大字梗圖混在一起；現在字佔比高的排前面，結果一張都沒少。

## 下載安裝

1. 到 [Releases](../../releases/latest) 下載最新的 `AzuGallery-…apk`。
2. 在手機上打開 APK，照畫面允許「安裝不明來源的應用程式」。
3. 已經裝過舊版的話，直接裝新版就會更新，資料和設定都會留著。

需要 Android 8.0 以上、ARM 處理器的手機或平板（也就是幾乎所有的手機）。套件名稱是 `com.azucat.gallery`，可以跟原版 Fossify Gallery 同時安裝。

## 常見問題

**安裝時被擋下來？**
- 手機說「不允許安裝不明來源的應用程式」：到系統設定，允許你用來開 APK 的 App（瀏覽器或檔案管理）安裝應用程式。
- realme、OPPO 等手機會先跳安全檢查畫面，按「繼續安裝」就好。
- 顯示「應用程式未安裝」或「套件與現有套件衝突」：通常是手機上已經有另一把簽章做的同名 App。先確認下載的是這裡的 APK；還是不行請回報。

**怎麼確認下載的檔案沒被改過？**
每個 Release 都附 `.sha256` 檔，也寫在說明裡。在電腦上用 PowerShell 算一次，跟上面的值一樣就沒問題：

```powershell
Get-FileHash .\AzuGallery-1.14.3-azu22.apk -Algorithm SHA256
```

簽章憑證的 SHA-256 每一版都一樣，也寫在 Release 說明裡。

**怎麼回報問題？**
- App 裡「關於」→「回報問題」：會整理出手機型號、系統版本、App 版本和上次閃退的錯誤訊息，看過、改過再按「傳送」開回報表單，不用登入，也不會自動送出。
- 或到 [Issues](../../issues) 開一則，請附手機型號和 Android 版本。

## 贊助

覺得好用的話，可以到 [Ko-fi 請我喝杯咖啡](https://ko-fi.com/azucatcom)。不贊助也能使用全部功能。

台灣用戶可以用新台幣贊助：每次 NT$50 起，金額自由填寫，可用信用卡、超商代碼或 ATM 付款。贊助不會解鎖任何功能，App 全部免費使用。

## 聯絡

聯絡信箱：xupejcj6046@protonmail.com

## 授權

以 [GPL-3.0](LICENSE) 授權釋出，改自 [Fossify Gallery](https://github.com/FossifyOrg/Gallery)，原作者是 Fossify 的所有貢獻者。文字辨識模型 PP-OCRv5 來自 PaddlePaddle（Apache-2.0）。修改清單和編譯方法見 [AZU-NOTICE.md](AZU-NOTICE.md)。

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
