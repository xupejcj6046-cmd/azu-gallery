"""用一批一般的照片（ref/ 和 img/）算每個詞的「一般照片的分數」平均和標準差，存成 out/ref_stats.npy。照手機的算法（壓縮模型 + int8）。
另外把這批照片的圖片向量（int8）存成 out/ref_q.npy：App 搜任意文字時，用它們當場算「一般照片」的分數（pack_text.py 會包進去）。"""
import glob, os, struct, sys
import numpy as np
os.environ["TF_CPP_MIN_LOG_LEVEL"] = "3"
import tensorflow as tf
from clip_pc import HERE, load_image
sys.stdout.reconfigure(encoding="utf-8")
raw = open(os.path.join(HERE, "out", "azu_ai_vocab.bin"), "rb").read()
ver, n, dim = struct.unpack("<iii", raw[4:16])
vocab = np.frombuffer(raw[16:16 + n * dim], dtype=np.int8).reshape(n, dim).astype(np.int32)
it = tf.lite.Interpreter(model_path=os.path.join(HERE, "tfl_out4", "vision_static_dynamic_range_quant.tflite"), num_threads=4)
it.allocate_tensors(); i0 = it.get_input_details()[0]["index"]; o0 = it.get_output_details()[0]["index"]
files = sorted(glob.glob(os.path.join(HERE, "ref", "*.jpg"))) + sorted(glob.glob(os.path.join(HERE, "img", "*.jpg")))
S = []
QS = []
for f in files:
    try:
        x = load_image(f)
    except Exception:
        continue
    it.set_tensor(i0, x.transpose(1, 2, 0)[None].astype(np.float32)); it.invoke()
    e = it.get_tensor(o0)[0]; q = np.clip(np.round(e / np.linalg.norm(e) * 127), -127, 127).astype(np.int32)
    S.append((vocab @ q) / (127.0 * 127.0))
    QS.append(q.astype(np.int8))
S = np.stack(S)
np.save(os.path.join(HERE, "out", "ref_stats.npy"), np.stack([S.mean(0), S.std(0)]).astype(np.float32))
np.save(os.path.join(HERE, "out", "ref_q.npy"), np.stack(QS))
print("基準照片 %d 張；各詞平均分數 %.3f～%.3f，標準差 %.3f～%.3f" % (len(S), S.mean(0).min(), S.mean(0).max(), S.std(0).min(), S.std(0).max()))
