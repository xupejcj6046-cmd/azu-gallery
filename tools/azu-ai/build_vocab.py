"""把 vocab_src.txt 做成 App 用的兩個檔：
  out/azu_ai_vocab.tsv  每行：代號 <TAB> 上層的編號（沒有是 -1） <TAB> 中文說法（逗號分隔） <TAB> 英文說法 <TAB> 「也算」的詞的編號（逗號分隔，可空白）
  out/azu_ai_vocab.bin  'AZV1' + 版本(int32) + 個數(int32) + 維度(int32) + 個數×維度 個 int8（文字向量 ×127）
  out/vocab_z.npy       每個詞的門檻（給 pack_vocab.py 用）
用法：venv/Scripts/python build_vocab.py [版本號]"""
import os
import struct
import sys

import numpy as np
import onnxruntime as ort

from clip_pc import HERE, Tokenizer

sys.stdout.reconfigure(encoding="utf-8")
VERSION = int(sys.argv[1]) if len(sys.argv) > 1 else 1
MODEL = os.path.join(HERE, "dl", "TinyCLIP-ViT-8M-16-Text-3M-YFCC15M")
TEMPLATES = ["a photo of {}", "a picture of {}", "{}"]

rows = []
for line in open(os.path.join(HERE, "vocab_src.txt"), encoding="utf-8"):
    line = line.strip()
    if not line or line.startswith("#"):
        continue
    parts = [p.strip() for p in line.split("|")]
    assert 5 <= len(parts) <= 7, line
    parts += [""] * (7 - len(parts))
    key, prompt, parent, zh, en, also, z = parts
    rows.append(dict(key=key, prompts=[x.strip() for x in prompt.split(";") if x.strip()], parent=parent,
                     zh=[a.strip() for a in zh.split(",") if a.strip()], en=[a.strip().lower() for a in en.split(",") if a.strip()],
                     also=[a.strip() for a in also.split(",") if a.strip()], z=float(z) if z else 4.0))
keys = [r["key"] for r in rows]
assert len(set(keys)) == len(keys), [k for k in keys if keys.count(k) > 1]
index = {k: i for i, k in enumerate(keys)}
for r in rows:
    assert not r["parent"] or r["parent"] in index, r
    assert all(a in index for a in r["also"]), r
    assert r["zh"], r
    for a in r["zh"] + r["en"]:
        assert "\t" not in a and "," not in a
# 上層不能繞成一圈
for r in rows:
    seen, p = set(), r["parent"]
    while p:
        assert p not in seen, r
        seen.add(p)
        p = rows[index[p]]["parent"]

tok = Tokenizer(os.path.join(MODEL, "tokenizer.json"))
sess = ort.InferenceSession(os.path.join(MODEL, "text.onnx"), providers=["CPUExecutionProvider"])


def embed(text):
    ids = np.array([tok.encode(text)], dtype=np.int64)
    e = sess.run(None, {"input_ids": ids, "attention_mask": np.ones_like(ids)})[0][0]
    return e / np.linalg.norm(e)


emb = []
for r in rows:
    e = sum(embed(t.format(p)) for p in r["prompts"] for t in TEMPLATES)
    emb.append(e / np.linalg.norm(e))
emb = np.stack(emb).astype(np.float32)
q = np.clip(np.round(emb * 127), -127, 127).astype(np.int8)

out = os.path.join(HERE, "out")
os.makedirs(out, exist_ok=True)
with open(os.path.join(out, "azu_ai_vocab.tsv"), "w", encoding="utf-8", newline="\n") as f:
    for r in rows:
        f.write("%s\t%d\t%s\t%s\t%s\n" % (r["key"], index[r["parent"]] if r["parent"] else -1, ",".join(r["zh"]), ",".join(r["en"]),
                                         ",".join(str(index[a]) for a in r["also"])))
with open(os.path.join(out, "azu_ai_vocab.bin"), "wb") as f:
    f.write(b"AZV1" + struct.pack("<iii", VERSION, len(rows), emb.shape[1]))
    f.write(q.tobytes())
np.save(os.path.join(out, "vocab_fp32.npy"), emb)
np.save(os.path.join(out, "vocab_z.npy"), np.array([r["z"] for r in rows], dtype=np.float32))
print("詞彙 %d 個，向量 %s，量化誤差（相似度）最低 %.4f" % (len(rows), emb.shape, ((q / 127.0) * emb).sum(1).min() / np.linalg.norm(q / 127.0, axis=1).max()))
aliases = {}
for r in rows:
    for a in r["zh"] + r["en"]:
        aliases.setdefault(a.lower(), []).append(r["key"])
dup = {a: k for a, k in aliases.items() if len(k) > 1}
print("同一個說法對到多個詞：", dup)
print("說法總數", len(aliases))
