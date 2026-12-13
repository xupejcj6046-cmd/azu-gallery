# 假圖床伺服器（azu24 圖床上傳的測試工具）

只在電腦上跑，給**模擬器上的 debug 版**測「上傳到圖床」用。不連正式站、不需要真的金鑰。
正式版（release）安裝檔裡沒有任何能改網址的地方，也不放行 http，這些工具對正式版沒有作用。

| 檔案 | 做什麼 |
|---|---|
| `server.mjs` | 假的 `/api/upload`：照圖床 `worker/index.js` 的規則回應，可以指定下一個請求要出什麼錯 |
| `gen_testdata.py` | 產生測試照片／影片（程式畫的色塊，EXIF、位置、序號都是假的） |
| `verify_received.py` | 檢查假伺服器收到的檔：位置、序號、擁有者有沒有拿掉，拍攝時間、相機型號、轉向還在不在 |
| `../imgbed-contract/run.mjs` | 本機圖床契約測試（開真的圖床程式的本機版，見最下面） |

## 1. 準備測試資料

```
python tools/fake-imgbed/gen_testdata.py out/set           # 12 個檔：有位置的 JPG／PNG／WebP／MP4、動態照片、HEIC、MOV、95／96 MB 影片…
python tools/fake-imgbed/gen_testdata.py out/b60 60 azu24b60
python tools/fake-imgbed/gen_testdata.py out/b500 500 azu24b500
adb -s <模擬器序號> push out/set /sdcard/Pictures/azu24/set   # b60、b500 同樣推上去，推完送媒體掃描
```

## 2. 開假伺服器

```
node tools/fake-imgbed/server.mjs --port 8787 --out ./received
# 要測自簽憑證（App 應該拒絕）：再加 --https-port 8443 --cert c.pem --key k.pem
```

- 收到的檔存在 `--out`，每筆自動檢查：EXIF／XMP 位置、相機序號、擁有者、JPG 小縮圖、JPG 結尾後面的東西、PNG eXIf、MP4 位置。
- 不存、不印金鑰：紀錄只寫「格式對不對」和 SHA-256 前 8 碼。
- `PORT+1`（預設 8788）是「轉址目標」，`GET /__steal_log` 看有沒有人被轉址過來（App 不跟轉址，應該永遠是 `[]`）。

控制（用瀏覽器或 curl 打）：

| 網址 | 作用 |
|---|---|
| `/__control?next=a,b,c` | 接下來幾個請求依序出這些狀況（見下表） |
| `/__control?mode=revoked` | 之後每個請求都當作金鑰作廢（`banned`、`keyday` 等同理；`mode=` 空白取消） |
| `/__control?slow=毫秒` | 配合 `next=slow`：收完檔後等多久才回 |
| `/__control?window=毫秒`、`clear_windows=1` | 改／清 15 分鐘 20 個的計數 |
| `/__log`、`/__reset` | 看紀錄、全部歸零 |

`next` 能用的狀況：`keyday`、`user`、`site`（三種每日額度滿）、`long`（長期保存額度滿）、`key_rate`（15 分鐘 20 個）、`ip`、`401`、`banned`、`blocked`、`redirect`、`500`、`502`（HTML 錯誤頁）、`drop_mid`（傳到一半斷線）、`slow_read`、`drop_after`（收完才斷）、`stored_drop`（存好了才斷）、`checksum`、`bad_json`、`huge_json`、`slow`。

## 3. 讓 debug 版連到假伺服器

debug 版有一個 adb 才叫得到的畫面 `AzuImgbedDebugActivity`（正式版沒有）：

```
S=<模擬器序號>; P=com.azucat.gallery.debug
A="adb -s $S shell am start -n $P/org.fossify.gallery.azu.AzuImgbedDebugActivity"
$A --es url http://10.0.2.2:8787/api/upload      # 只接受 10.0.2.2／localhost／127.0.0.1 的 /api/upload
$A --ez enable true --es hold keep               # 開功能、保存時間
$A --es key azk_<現場產生的 40 個英數字>           # 假金鑰；也可以在設定頁貼
$A --es enqueue /data/local/tmp/list.txt         # 清單檔一行一個路徑，直接加入排隊（會記時間）
$A --ez dump true                                # 把排隊和狀態印到 logcat（tag AzuImgbedDebug）
$A --ez wake true                                # 叫上傳工作起來
$A --ez reset true                               # 清空排隊、暫停、計數
$A --ez clear_key true                           # 刪掉金鑰
$A --ez delete_keystore true                     # 模擬換機：刪 Keystore 的鑰匙，金鑰檔還在但解不開
```

另外有：`timeout_ms`（每個檔最多傳多久）、`wifi_only`、`bbcode`、`single`（照一鍵單張的流程）。
用 Git Bash 下 adb 指令時先 `export MSYS_NO_PATHCONV=1`，不然 `/sdcard` 路徑會被改壞。

## 4. 每個情境前後比對原檔

```
adb -s $S shell 'cd /sdcard/Pictures/azu24 && for f in set/* b60/* b500/*; do echo "$(md5sum "$f" | cut -d" " -f1) $(stat -c "%s %Y" "$f") $f"; done' > before.txt
# …做情境…
# 同一行再跑一次存成 after.txt，diff before.txt after.txt 要沒有差別
python tools/fake-imgbed/verify_received.py received
```

## 5. 本機圖床契約測試

用 App 真的上傳程式打**圖床程式的本機版**（wrangler dev，本機假資料庫、假登入）。只讀圖床倉庫，不改它的檔案：

```
node tools/imgbed-contract/run.mjs --imgbed <圖床倉庫資料夾> --files out/set --gradle-root .
```

它會現場登入假帳號、產生兩把本機金鑰（一把作廢），用環境變數傳給 `AzuImgbedContractTest`（平常跑單元測試時沒有本機圖床，這個測試自動略過）。
跑完到圖床倉庫跑 `git status`，追蹤中的檔案要沒有變動。
