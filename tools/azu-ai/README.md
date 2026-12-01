# Azu 相簿：AI 看圖搜尋用的模型和詞彙表是怎麼做出來的

App 裡跟 AI 搜尋有關的檔案在 `app/src/azuAi/assets/azu_ai/`：

| 檔案 | 內容 | 怎麼來的 |
|---|---|---|
| `vision.tflite` | 看圖的模型（約 9 MB） | TinyCLIP ViT-8M/16 的「圖片」那一半，轉成 TFLite 格式並把權重壓成 8 位元 |
| `azu_ai_vocab.tsv` | 詞彙表：每個詞的代號、上層、中英文說法、「也算」的詞 | 從 `vocab_src.txt` 產生 |
| `azu_ai_vocab.bin` | 每個詞的向量（512 個數字）和「一般照片」的分數 | 用同一個模型的「文字」那一半在電腦上算好 |
| `text.tflite` | 「文字」那一半的模型本體（3 層，約 2.5 MB） | `text_cut.py` + `text_tf.py` |
| `azu_ai_text.bin` | 查詞表（4.9 萬個詞，8 位元）、投影矩陣、287 張一般照片的圖片向量（約 13.5 MB） | `pack_text.py` |
| `azu_ai_merges.txt` | 斷詞用的合併表（CLIP 的 BPE，OpenAI，MIT） | `pack_text.py` |
| `azu_ai_zh_en.tsv` | 中文描述組成英文用的小字典（顏色、數量、動作…約 300 條） | 就是這裡的 `zh_en.tsv` |

詞彙表的詞（三百多個）在電腦上先算好，最準；其他的描述（「a red bus」「海邊的狗」）在手機上用文字模型當場算。
中文描述會先用 `zh_en.tsv` 和詞彙表的中文說法拼成英文（模型只懂英文），有不認得的字就不用 AI。

## 模型來源和授權

- 模型：[TinyCLIP-ViT-8M-16-Text-3M-YFCC15M](https://huggingface.co/wkcn/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M)（Microsoft，MIT 授權）
- 用的是 ONNX 版：`onnx-community/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M-ONNX`，版本 `9463a9c508a344c837ffefe9d724f3827bf2dc79`，檔案 `onnx/model.onnx`
- 執行程式庫：LiteRT 1.4.2（`com.google.ai.edge.litert:litert`，Apache-2.0）

## 重做一次的步驟（在電腦上，Python 3.12）

```
python -m venv venv
venv/Scripts/python -m pip install onnx onnxruntime onnxsim onnx2tf tensorflow tf_keras onnx_graphsurgeon sng4onnx psutil pillow numpy
```

1. 下載 `model.onnx`、`tokenizer.json` 放到 `dl/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M/`。
2. `python split.py TinyCLIP-ViT-8M-16-Text-3M-YFCC15M`：拆成 `vision.onnx`（圖片）和 `text.onnx`（文字）。
3. 把 `vision.onnx` 的輸入固定成 1×3×224×224 並化簡（`onnxsim`），存成 `vision_static.onnx`。
4. `onnx2tf -i vision_static.onnx -o tfl_out -tb tf_converter -odrqt -rtpo Erf -n`，
   取 `vision_static_dynamic_range_quant.tflite` 當 `vision.tflite`。
   （`-rtpo Erf`：把 TFLite 沒有內建的 Erf 換成等效的算法，不然手機上要多帶一大包程式庫。）
5. `python tfl_eval.py <那個 tflite>`：確認跟原本的模型算出來的結果一樣。實測 60 張圖的相似度平均 0.9988、最低 0.9971。
6. `python build_vocab.py 1`：從 `vocab_src.txt` 產生 `out/azu_ai_vocab.tsv`（詞彙表）和 `out/azu_ai_vocab.bin`（每個詞的向量）。
7. `python refstats.py`：拿一批一般的照片（放在 `ref/` 和 `img/`）用同一個模型算出「一般照片對每個詞的分數」的平均和標準差，
   存成 `out/ref_stats.npy`。App 用它來判斷「這張圖在這個詞上有沒有比一般照片明顯高」。
   目前用的是 287 張公開照片：picsum.photos 的 227 張（編號 1、5、9…997，400×300）和 COCO val2017 的 60 張。照片本身沒有放進專案。
8. `python pack_vocab.py <版本號>`：把第 6、7 步的結果包成 `out/azu_ai_vocab_v2.bin`，複製成 App 裡的 `azu_ai_vocab.bin`。
   `vocab_src.txt` 第 7 欄有寫「門檻」的詞（目前只有「小孩」是 3），標準差會先乘上「門檻 ÷ 4」再存。

### 文字模型（搜任意描述）

9. `python text_cut.py`：從 `text.onnx` 取出查詞表（`out/token_emb.npy`）和投影矩陣（`out/text_proj.npy`）。
10. `python text_tf.py`：用 TensorFlow 照原架構重建文字模型、搬權重、轉成 `out/text.tflite`（8 位元權重）。
    不用 onnx2tf 是因為它轉出來的結果不對（相似度只有 0.64～0.92）；自己建的跟原模型比相似度 ≥ 0.9995。
11. `python pack_text.py`：包成 `out/azu_ai_text.bin`、`out/azu_ai_merges.txt`（要先跑過第 7 步，會用到 `out/ref_q.npy`）。
    把 `text.tflite`、`azu_ai_text.bin`、`azu_ai_merges.txt` 和 `zh_en.tsv`（改名 `azu_ai_zh_en.tsv`）複製到 App。
    查詞表沒有刪減：試過只留常用的詞，斷詞結果變了，「pikachu」「koala」的相似度掉到 0.7 左右，所以整張留著。

## 改詞彙表

改 `vocab_src.txt`（格式寫在檔頭），重跑第 6～8 步，第 8 步的版本號要加一（目前是 3），把兩個檔複製到 `app/src/azuAi/assets/azu_ai/`。
第 7 步也會重做 `out/ref_q.npy`，照片沒換的話第 11 步不用重跑。
手機上已經掃過的照片不用重掃：App 看到詞彙表版本變了，只會把分數重算一次。

## 換模型

換了模型，`AzuAi.kt` 裡的 `MODEL_VERSION` 要加一（手機上會全部重掃），詞彙表也要用新模型的文字那一半重算。
