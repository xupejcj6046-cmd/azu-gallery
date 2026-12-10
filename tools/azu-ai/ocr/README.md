# 阿梓相簿：用圖片上的字搜尋（OCR）的模型是怎麼做出來的

App 裡的檔案在 `app/src/azuAi/assets/azu_ai/`（跟 AI 看圖搜尋放一起，`-NoAi` 編的版本不帶）：

| 檔案 | 內容 | 大小 |
|---|---|---|
| `ocr_det.tflite` | 找字模型：輸入 1×640×640×3，輸出每個點「這裡有字」的機率 | 1.4 MB |
| `ocr_rec.tflite` | 認字模型：輸入 1×48×480×3，輸出 60 格 × 18,385 個字的機率（CTC） | 5.1 MB |
| `ocr_keys.txt` | 字表（第 1 個是 CTC 的空白、最後一個是空格） | 74 KB |
| `azu_ocr_t2s.txt` | 繁轉簡字表（一行「繁簡」兩個字），搜尋時兩邊都轉簡體再比 | 21 KB |

## 來源和授權

- PaddleOCR PP-OCRv5 mobile（Apache-2.0），用 Hugging Face 上 PaddlePaddle 官方（已驗證組織）的 ONNX 版：
  - `PaddlePaddle/PP-OCRv5_mobile_det_onnx` 版本 `e6f4fa85f00e168c862bc462aebca69eef9b3d3d`
  - `PaddlePaddle/PP-OCRv5_mobile_rec_onnx` 版本 `ed152b8b495f84de93cda5709d768548a9127622`
- OpenCC（BYVoid/OpenCC，Apache-2.0）的 `data/dictionary/TSCharacters.txt`，commit `5c764a5a886f46eb365656ed91a0410d7162fac6`
- 每個下載檔的 SHA-256 寫死在 `download.py`，重下不一樣就停。

## 重做一次（Python 3.12，獨立的 venv）

```
python -m venv venv
venv/Scripts/python -m pip install numpy onnx onnxruntime onnxsim onnx2tf tensorflow tf_keras onnx_graphsurgeon sng4onnx psutil pillow pyyaml opencv-python-headless ai-edge-litert ai-edge-quantizer
```

下載的檔放在一個新的、空的資料夾（跟這些程式分開）；讀下載檔的程式都用 `python -I` 跑。

1. `python -I download.py <下載資料夾>`：核對來源（官方帳號、版本、授權、SHA-256）後下載。
2. `python -I convert.py <下載資料夾> <工作資料夾> 640 480`：轉成 TFLite（找字邊長 640、認字寬 480），產生字表、繁轉簡表，放在 `<工作資料夾>/out/`。
   - 只壓權重、運算照樣 32 位元（一般的 8 位元壓縮會讓認字從 98% 掉到 93%）。
   - 認字模型只壓權重 2 萬個以上的層（CONV、全連接、BATCH_MATMUL），前段的小層不壓（壓了掉到 86%）。
3. `python -I gen_test.py <測試圖資料夾>`：用程式自己畫 26 張測試圖（梗圖、漫畫直排、截圖、沒字的照片…）和 `truth.tsv`（答案）、`queries.tsv`（搜尋詞和該找到的圖）。
4. `python -I ocr_pc.py run <out> <測試圖資料夾> <結果.tsv>`：跟手機（`AzuOcr.kt`、`AzuOcrText.kt`）同一套流程讀字。
5. `python -I ocr_pc.py score <out> <測試圖資料夾> <結果.tsv>`：字元正確率、搜尋命中率、誤判、每張耗時。
   手機上的結果也能打分數：debug 版有 `AzuOcrBenchActivity`，`adb push` 測試圖到 `Android/data/org.fossify.gallery.debug/files/ocrbench/`，跑完 `adb pull` 那裡的 `results.tsv`。
6. 把 `out/` 裡的 4 個檔複製到 `app/src/azuAi/assets/azu_ai/`。換了模型或讀字的做法，`AzuOcr.kt` 的 `MODEL_VERSION` 要加一（手機上會全部重讀）。

## 讀一張圖的步驟（手機和電腦一樣）

1. 縮圖：總像素最多 600 萬；照片方向轉正；透明的地方墊白底。
2. 找字：一般的圖整張縮到 640 以內；長條圖（長邊是短邊 2 倍以上）短邊縮到 480，沿長邊切成重疊 1/6 的格子（最多 12 格）。
3. 機率 > 0.3 的點用 8 連通連成一塊一塊，平均機率 ≥ 0.6、短邊 ≥ 3 的才算；互相疊很多、大小差不多的合併（漫畫直排常被切成上下兩塊）；往外擴一圈。
4. 每個字框從縮圖裁下來：高是寬 1.5 倍以上的當直排、逆時針轉 90 度；不是明顯橫的、橫著認又沒把握（信心 < 0.85）的，試著按直的空白切成好幾欄直排認，取信心高的。
5. 縮成高 48，寬超過 480 的在字跟字的空隙切開分段認。每格取機率最高的字、去掉重複和空白；平均信心 ≥ 0.5 才留，只有一個英文字母或數字的不留（條紋常被認成 0、O）。
6. 存的是正規化後的字（全形轉半形、小寫、繁轉簡、只留字母和數字），每段一行。搜尋詞也同樣正規化，在同一段或相鄰兩段接起來裡找。
