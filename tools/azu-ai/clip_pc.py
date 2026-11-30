"""在電腦上跑 TinyCLIP（onnxruntime）：斷詞、圖片前處理、算圖片／文字向量。給評估和產生詞彙向量用。"""
import json
import os
import re

import numpy as np
import onnxruntime as ort
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
MEAN = np.array([0.48145466, 0.4578275, 0.40821073], dtype=np.float32)
STD = np.array([0.26862954, 0.26130258, 0.27577711], dtype=np.float32)


class Tokenizer:
    def __init__(self, path):
        t = json.load(open(path, encoding="utf-8"))
        self.vocab = t["model"]["vocab"]
        merges = t["model"]["merges"]
        self.ranks = {}
        for i, m in enumerate(merges):
            pair = tuple(m.split(" ")) if isinstance(m, str) else tuple(m)
            self.ranks[pair] = i
        self.sot = self.vocab["<|startoftext|>"]
        self.eot = self.vocab["<|endoftext|>"]

    def bpe(self, word):
        parts = list(word[:-1]) + [word[-1] + "</w>"]
        while len(parts) > 1:
            best = None
            for i in range(len(parts) - 1):
                r = self.ranks.get((parts[i], parts[i + 1]))
                if r is not None and (best is None or r < best[0]):
                    best = (r, i)
            if best is None:
                break
            i = best[1]
            parts[i:i + 2] = [parts[i] + parts[i + 1]]
        return parts

    def encode(self, text):
        text = re.sub(r"\s+", " ", text.lower()).strip()
        ids = [self.sot]
        for word in re.findall(r"[a-z]+|[0-9]|[^\sa-z0-9]+", text):
            for piece in self.bpe(word):
                ids.append(self.vocab.get(piece, self.eot))
        ids.append(self.eot)
        return ids


def load_image(path, size=224):
    im = Image.open(path)
    try:
        from PIL import ImageOps
        im = ImageOps.exif_transpose(im)
    except Exception:
        pass
    im = im.convert("RGB")
    w, h = im.size
    s = size / min(w, h)
    im = im.resize((max(size, round(w * s)), max(size, round(h * s))), Image.BICUBIC)
    w, h = im.size
    l, t = (w - size) // 2, (h - size) // 2
    im = im.crop((l, t, l + size, t + size))
    a = (np.asarray(im, dtype=np.float32) / 255.0 - MEAN) / STD
    return a.transpose(2, 0, 1)


class Clip:
    def __init__(self, folder, model_file="model.onnx", threads=4):
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        self.s = ort.InferenceSession(os.path.join(folder, model_file), so, providers=["CPUExecutionProvider"])
        self.tok = Tokenizer(os.path.join(folder, "tokenizer.json"))
        self.dummy_ids = np.array([self.tok.encode("a")], dtype=np.int64)
        self.dummy_px = np.zeros((1, 3, 224, 224), dtype=np.float32)

    def image_embeds(self, arrays):
        out = []
        for a in arrays:
            e = self.s.run(["image_embeds"], {"input_ids": self.dummy_ids, "attention_mask": np.ones_like(self.dummy_ids),
                                              "pixel_values": a[None].astype(np.float32)})[0][0]
            out.append(e / np.linalg.norm(e))
        return np.stack(out)

    def text_embeds(self, texts):
        out = []
        for t in texts:
            ids = np.array([self.tok.encode(t)], dtype=np.int64)
            e = self.s.run(["text_embeds"], {"input_ids": ids, "attention_mask": np.ones_like(ids), "pixel_values": self.dummy_px})[0][0]
            out.append(e / np.linalg.norm(e))
        return np.stack(out)
