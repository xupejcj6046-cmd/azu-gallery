"""把詞的向量（out/azu_ai_vocab.bin，build_vocab.py 做的）和「一般照片的分數」（out/ref_stats.npy，refstats.py 做的）
包成 App 用的檔：out/azu_ai_vocab_v2.bin，複製到 app/src/azuAi/assets/azu_ai/azu_ai_vocab.bin。
格式：'AZV2' + 版本(int32) + 個數(int32) + 維度(int32) + 個數×維度 個 int8 + 個數 個 float32（平均）+ 個數 個 float32（標準差）
用法：python pack_vocab.py <版本號>"""
import os
import struct
import sys

import numpy as np

here = os.path.dirname(os.path.abspath(__file__))
version = int(sys.argv[1])
raw = open(os.path.join(here, "out", "azu_ai_vocab.bin"), "rb").read()
_, n, dim = struct.unpack("<iii", raw[4:16])
vectors = raw[16:16 + n * dim]
mean, std = np.load(os.path.join(here, "out", "ref_stats.npy"))
assert mean.shape == (n,) and std.shape == (n,) and float(std.min()) > 0.005
with open(os.path.join(here, "out", "azu_ai_vocab_v2.bin"), "wb") as f:
    f.write(b"AZV2" + struct.pack("<iii", version, n, dim) + vectors + mean.astype("<f4").tobytes() + std.astype("<f4").tobytes())
print("ok", n, "words, version", version)
