# 把 PP-OCRv5 mobile 的 ONNX 模型轉成 App 用的 TFLite，並產生字表。
# 用法：python -I convert.py <download.py 下載的資料夾> <工作資料夾> [找字邊長，預設 640] [認字寬度，預設 480]
#
# 產出（在工作資料夾的 out/ 裡）：
#   ocr_det.tflite：找字模型，輸入 1×邊長×邊長×3（NHWC），輸出 1×1×邊長×邊長 的「這裡有字」機率
#   ocr_rec.tflite：認字模型，輸入 1×48×寬×3，輸出 1×(寬/8)×18385 的每一格各字的機率（CTC）
#   azu_ocr_t2s.txt：繁轉簡字表（OpenCC）
#   ocr_keys.txt：字表（第 1 個是 CTC 的空白，最後一個是空格；中間照 inference.yml 的順序）
#
# 轉檔的坑（12/02 研究時試出來的，見決策紀錄「用圖片上的字搜尋（OCR）」）：
#   - 一般的 8 位元壓縮（dynamic range）連運算中間的數字也壓，認字掉到 93%。改成「只壓權重、運算照樣 32 位元」。
#   - 認字模型前段的小層連權重都不能壓（掉到 86%），只壓權重 2 萬個以上的層。
import os
import re
import shutil
import subprocess
import sys

import numpy as np
import onnx
import yaml
from onnxsim import simplify

sys.stdout.reconfigure(encoding="utf-8")  # 用 python -I 跑時不吃 PYTHONIOENCODING

src, work = sys.argv[1], sys.argv[2]
DET = int(sys.argv[3]) if len(sys.argv) > 3 else 640
REC_W = int(sys.argv[4]) if len(sys.argv) > 4 else 480
REC_H = 48
MIN_WEIGHTS = 20000
TAB, NL = chr(9), chr(10)
VENV_BIN = os.path.dirname(sys.executable)

os.makedirs(work, exist_ok=True)
out = os.path.join(work, "out")
os.makedirs(out, exist_ok=True)


def fix_shape(onnx_in, onnx_out, shape):
    """把動態的輸入大小固定下來（TFLite 在手機上用固定大小最快），再化簡"""
    m = onnx.load(onnx_in)
    m, ok = simplify(m, overwrite_input_shapes={"x": shape})
    assert ok, "onnxsim 化簡失敗"
    onnx.save(m, onnx_out)


def to_tflite(onnx_path, name):
    """onnx2tf：轉成 32 位元的 TFLite（輸入改成 NHWC）"""
    d = os.path.join(work, name + "_tf")
    shutil.rmtree(d, ignore_errors=True)
    exe = os.path.join(VENV_BIN, "onnx2tf.exe" if os.name == "nt" else "onnx2tf")
    subprocess.run([exe, "-i", onnx_path, "-o", d, "-n"], check=True, stdout=subprocess.DEVNULL)
    base = os.path.splitext(os.path.basename(onnx_path))[0]
    return os.path.join(d, base + "_float32.tflite")


def quantize_weights(tfl_in, tfl_out, min_weights):
    """只把權重 min_weights 個以上的 CONV／全連接層的權重壓成 8 位元，運算照樣用 32 位元"""
    from ai_edge_litert.interpreter import Interpreter
    from ai_edge_quantizer import quantizer, recipe_manager, qtyping

    it = Interpreter(model_path=tfl_in)
    tensors = {t["index"]: t for t in it.get_tensor_details()}
    O = qtyping.TFLOperationName
    # BATCH_MATMUL：onnx2tf 把認字模型裡的全連接層（含最後 120×18385 的字表層，佔大半大小）轉成這種
    names = {"CONV_2D": O.CONV_2D, "FULLY_CONNECTED": O.FULLY_CONNECTED, "DEPTHWISE_CONV_2D": O.DEPTHWISE_CONV_2D, "BATCH_MATMUL": O.BATCH_MATMUL}
    ops = it._get_ops_details()
    inputs = {d["index"] for d in it.get_input_details()}
    produced = {k for op in ops for k in op["outputs"]} | inputs  # 不是常數的張量
    rm = recipe_manager.RecipeManager()
    n = 0
    for op in ops:
        if op["op_name"] in names:
            w = tensors[op["inputs"][1]]
            # 只壓「權重是固定常數」的（BATCH_MATMUL 也有兩邊都是運算結果的，那種不能壓）
            constant = w["index"] not in produced
            if constant and int(np.prod(w["shape"])) >= min_weights:
                out_name = tensors[op["outputs"][0]]["name"]
                rm.add_weight_only_config(regex="^" + re.escape(out_name) + ";$", operation_name=names[op["op_name"]], num_bits=8)
                n += 1
    q = quantizer.Quantizer(tfl_in)
    q.load_quantization_recipe(rm.get_quantization_recipe())
    q.quantize().export_model(tfl_out, overwrite=True)
    print(f"{os.path.basename(tfl_out)}：壓了 {n} 層，{os.path.getsize(tfl_out):,} bytes")


# 字表
with open(os.path.join(src, "rec", "inference.yml"), encoding="utf-8") as f:
    meta = yaml.safe_load(f)
chars = meta["PostProcess"]["character_dict"]
chars = [str(c) for c in chars]
# 大多是一個字；少數是國旗表情這種好幾個碼點組成的（照樣當一個「字」）
assert all(c and "\n" not in c for c in chars), "字表裡有空的或換行"
keys = ["<blank>"] + chars + [" "]
with open(os.path.join(out, "ocr_keys.txt"), "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(keys) + "\n")
print(f"ocr_keys.txt：{len(keys)} 個（含空白和空格）")

# 繁轉簡字表（搜尋時兩邊都轉成簡體再比，打繁體找得到簡體梗圖，反過來也可以）：
# OpenCC 的 TSCharacters.txt，一個繁體字有好幾個對應時取第一個；只留一個字對一個字、都在 BMP 裡的。
# 一個字一行：「繁簡」兩個字，沒有分隔符號。
pairs = []
with open(os.path.join(src, "opencc", "TSCharacters.txt"), encoding="utf-8") as f:
    for line in f:
        if line.startswith("#") or TAB not in line:
            continue
        t, vals = line.rstrip(NL).split(TAB, 1)
        v = vals.split(" ")[0]
        if len(t) == 1 and len(v) == 1 and t != v and ord(t) < 0x10000 and ord(v) < 0x10000:
            pairs.append(t + v)
with open(os.path.join(out, "azu_ocr_t2s.txt"), "w", encoding="utf-8", newline=NL) as f:
    f.write(NL.join(pairs) + NL)
print(f"azu_ocr_t2s.txt：{len(pairs)} 個字")

# 找字：全部的層都只壓權重（12/02 試過，找字模型不受影響）
det_onnx = os.path.join(work, f"det{DET}.onnx")
fix_shape(os.path.join(src, "det", "inference.onnx"), det_onnx, [1, 3, DET, DET])
quantize_weights(to_tflite(det_onnx, f"det{DET}"), os.path.join(out, "ocr_det.tflite"), 0)

# 認字：只壓大的層
rec_onnx = os.path.join(work, f"rec{REC_W}.onnx")
fix_shape(os.path.join(src, "rec", "inference.onnx"), rec_onnx, [1, 3, REC_H, REC_W])
rec_f32 = to_tflite(rec_onnx, f"rec{REC_W}")
shutil.copy(rec_f32, os.path.join(work, f"rec{REC_W}_float32.tflite"))
quantize_weights(rec_f32, os.path.join(out, "ocr_rec.tflite"), MIN_WEIGHTS)
print("OK", out)
