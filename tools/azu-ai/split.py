"""把合在一起的 TinyCLIP 拆出「只看圖」的模型，再做 8 位元壓縮，並比較壓縮前後的差異。
用法：venv/Scripts/python split.py <模型資料夾名>"""
import glob
import os
import sys

import numpy as np
import onnx
import onnx.utils
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic

from clip_pc import HERE, load_image

sys.stdout.reconfigure(encoding="utf-8")
name = sys.argv[1]
d = os.path.join(HERE, "dl", name)
full = os.path.join(d, "model.onnx")
vis = os.path.join(d, "vision.onnx")
txt = os.path.join(d, "text.onnx")
if not os.path.exists(vis):
    onnx.utils.extract_model(full, vis, ["pixel_values"], ["image_embeds"])
if not os.path.exists(txt):
    onnx.utils.extract_model(full, txt, ["input_ids", "attention_mask"], ["text_embeds"])
m = onnx.load(vis)
ops = sorted({n.op_type for n in m.graph.node})
print("opset", [(o.domain, o.version) for o in m.opset_import])
print("vision ops:", " ".join(ops))
print("vision.onnx %.1f MB, text.onnx %.1f MB" % (os.path.getsize(vis) / 1048576, os.path.getsize(txt) / 1048576))

variants = {}
for tag, kwargs in (("int8", dict(weight_type=QuantType.QInt8)), ("uint8", dict(weight_type=QuantType.QUInt8)),
                    ("int8_mm", dict(weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gemm"]))):
    out = os.path.join(d, "vision_%s.onnx" % tag)
    if not os.path.exists(out):
        try:
            quantize_dynamic(vis, out, **kwargs)
        except Exception as e:
            print(tag, "失敗", repr(e)[:200])
            continue
    variants[tag] = out
    print("vision_%s.onnx %.1f MB" % (tag, os.path.getsize(out) / 1048576))

files = sorted(glob.glob(os.path.join(HERE, "img", "*.jpg")))
arrays = np.stack([load_image(f) for f in files]).astype(np.float32)


def run(path):
    s = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
    out = np.concatenate([s.run(None, {"pixel_values": arrays[i:i + 1]})[0] for i in range(len(arrays))])
    return out / np.linalg.norm(out, axis=1, keepdims=True)


base = run(vis)
np.save(os.path.join(d, "img_fp32.npy"), base)
for tag, path in variants.items():
    try:
        e = run(path)
    except Exception as ex:
        print(tag, "跑不起來", repr(ex)[:300])
        continue
    np.save(os.path.join(d, "img_%s.npy" % tag), e)
    cos = (base * e).sum(1)
    print("%s 跟原版的相似度：平均 %.4f 最低 %.4f" % (tag, cos.mean(), cos.min()))
