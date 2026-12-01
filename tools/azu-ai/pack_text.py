"""把「搜任意文字」要用的東西包成 App 用的檔（放到 app/src/azuAi/assets/azu_ai/）：
  out/azu_ai_text.bin    查詞表（8 位元）、投影矩陣、一般照片的圖片向量
  out/azu_ai_merges.txt  斷詞用的合併表（CLIP 的 BPE；詞號可以從這張表直接推出來）
  out/text.tflite        文字模型（text_tf.py 做的）
需要先跑過：text_cut.py（取出查詞表和投影矩陣）、text_tf.py、refstats.py（out/ref_q.npy）

azu_ai_text.bin 格式（小端序）：
  'AZT1' + 詞數(int32) + 維度(int32) + 輸出維度(int32) + 長度(int32) + 一般照片張數(int32)
  + 詞數 個 float32（每個詞的比例）
  + 維度×輸出維度 個 float32（投影矩陣，一列一列）
  + 張數×512 個 int8（一般照片的圖片向量 ×127）
  + 詞數×維度 個 int8（查詞表：實際值 = int8 × 那個詞的比例）
"""
import json, os, struct, sys
import numpy as np

sys.stdout.reconfigure(encoding="utf-8")
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "out")
M = os.path.join(HERE, "dl", "TinyCLIP-ViT-8M-16-Text-3M-YFCC15M")
SEQ = 32

E = np.load(os.path.join(OUT, "token_emb.npy")).astype(np.float32)
P = np.load(os.path.join(OUT, "text_proj.npy")).astype(np.float32)
R = np.load(os.path.join(OUT, "ref_q.npy")).astype(np.int8)
n, dim = E.shape
assert P.shape == (dim, 512) and R.shape[1] == 512
scale = np.abs(E).max(1) / 127.0
scale[scale == 0] = 1.0
Q = np.clip(np.round(E / scale[:, None]), -127, 127).astype(np.int8)
with open(os.path.join(OUT, "azu_ai_text.bin"), "wb") as f:
    f.write(b"AZT1" + struct.pack("<iiiii", n, dim, 512, SEQ, R.shape[0]))
    f.write(scale.astype("<f4").tobytes())
    f.write(P.astype("<f4").tobytes())
    f.write(R.tobytes())
    f.write(Q.tobytes())

t = json.load(open(os.path.join(M, "tokenizer.json"), encoding="utf-8"))
merges = [m if isinstance(m, str) else " ".join(m) for m in t["model"]["merges"]]
assert len(merges) + 512 + 2 == n
with open(os.path.join(OUT, "azu_ai_merges.txt"), "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(merges) + "\n")
print("azu_ai_text.bin", os.path.getsize(os.path.join(OUT, "azu_ai_text.bin")), "bytes；合併表", len(merges), "條")
