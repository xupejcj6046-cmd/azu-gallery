"""把 TinyCLIP 的文字模型拆成手機好用的樣子：
  - 查詞表（token embedding，4.9 萬 × 256）不放在模型裡，App 自己查（存成 8 位元）
  - 長度固定 32 個 token、注意力遮罩固定全 1（CLIP 本來就是只看前面的字，後面補的字不影響 EOS 那一格）
  - 模型輸出每一格的最後一層結果（256 維），App 取 EOS 那一格、再乘上投影矩陣（256 → 512）
產出：text_static.onnx（輸入 embeds [1,32,256]，輸出 hidden [1,32,256]）、out/text_proj.npy、out/token_emb.npy
"""
import os, sys
import numpy as np
import onnx
from onnx import helper, TensorProto, numpy_helper
import onnx_graphsurgeon as gs
from onnxsim import simplify

HERE = os.path.dirname(os.path.abspath(__file__))
M = os.path.join(HERE, "dl", "TinyCLIP-ViT-8M-16-Text-3M-YFCC15M")
L = 32
model = onnx.load(os.path.join(M, "text.onnx"))
g = gs.import_onnx(model)
tensors = g.tensors()
ids = tensors["input_ids"]; mask = tensors["attention_mask"]

# 找查詞表的 Gather
tok_w = tensors["text_model.embeddings.token_embedding.weight"]
gather = [n for n in g.nodes if n.op == "Gather" and n.inputs[0] is tok_w][0]
emb_out = gather.outputs[0]
np.save(os.path.join(HERE, "out", "token_emb.npy"), tok_w.values.astype(np.float32))

# 找最後的投影 MatMul（256 → 512）和它前面那個「取 EOS 那一格」
proj = [n for n in g.nodes if n.op == "MatMul" and isinstance(n.inputs[1], gs.Constant) and list(n.inputs[1].values.shape) == [256, 512]][0]
np.save(os.path.join(HERE, "out", "text_proj.npy"), proj.inputs[1].values.astype(np.float32))
pooled = proj.inputs[0]
pool_node = pooled.inputs[0]
print("pool node", pool_node.op, [i.name for i in pool_node.inputs])
# 往上找到 [batch, seq, 256] 的那個張量（最後一層 LayerNorm 的輸出）
hidden = None
stack = [pool_node]
seen = set()
while stack:
    n = stack.pop()
    if id(n) in seen:
        continue
    seen.add(id(n))
    for t in n.inputs:
        if isinstance(t, gs.Variable) and t.inputs:
            src = t.inputs[0]
            if src.op in ("Add",) and any(isinstance(x, gs.Constant) and x.name.endswith("final_layer_norm.bias") for x in src.inputs):
                hidden = t
            stack.append(src)
assert hidden is not None, "找不到 final_layer_norm"
print("hidden", hidden.name)

new_in = gs.Variable("embeds", dtype=np.float32, shape=[1, L, 256])
for n in list(g.nodes):
    for k, t in enumerate(n.inputs):
        if t is emb_out:
            n.inputs[k] = new_in
gather.outputs.clear()
hidden.dtype = np.float32
hidden.shape = [1, L, 256]
g.inputs = [new_in, ids, mask]
g.outputs = [hidden]
g.cleanup().toposort()
m2 = gs.export_onnx(g)
# input_ids 只剩拿來算位置／遮罩的形狀用；固定成 [1, L]，遮罩固定全 1，再化簡掉
m2, ok = simplify(m2, overwrite_input_shapes={"embeds": [1, L, 256], "input_ids": [1, L], "attention_mask": [1, L]})
assert ok
g = gs.import_onnx(m2)
names = [i.name for i in g.inputs]
print("inputs after simplify", names)
# 把還留著的 input_ids／attention_mask 換成常數
for t in list(g.inputs):
    if t.name == "attention_mask":
        c = gs.Constant("mask_ones", np.ones((1, L), dtype=np.int64))
        for n in list(g.nodes):
            for k, x in enumerate(n.inputs):
                if x is t:
                    n.inputs[k] = c
    if t.name == "input_ids":
        c = gs.Constant("ids_zeros", np.zeros((1, L), dtype=np.int64))
        for n in list(g.nodes):
            for k, x in enumerate(n.inputs):
                if x is t:
                    n.inputs[k] = c
g.inputs = [t for t in g.inputs if t.name == "embeds"]
g.cleanup().toposort()
m3 = gs.export_onnx(g)
m3, ok = simplify(m3)
assert ok
onnx.save(m3, os.path.join(M, "text_static.onnx"))
print("ops", sorted(set(n.op_type for n in m3.graph.node)))
print("輸入", [(i.name, [d.dim_value for d in i.type.tensor_type.shape.dim]) for i in m3.graph.input])
print("輸出", [(i.name, [d.dim_value for d in i.type.tensor_type.shape.dim]) for i in m3.graph.output])
