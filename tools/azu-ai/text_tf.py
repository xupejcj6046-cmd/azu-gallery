"""用 TensorFlow 照 CLIP 文字模型的架構重建（3 層、4 個頭、256 維），權重從 text.onnx 搬過來，轉成 TFLite。
（onnx2tf 自動轉出來的結果不對，相似度只有 0.64～0.92，所以自己建。）
輸入：embeds [1, 32, 256]（App 自己查詞表得到的 token 向量，位置向量在模型裡加）
輸出：hidden [1, 32, 256]（最後一層 LayerNorm 之後；App 取 EOS 那一格、乘投影矩陣）
產出：out/text.tflite
"""
import os, sys
import numpy as np
import onnx
from onnx import numpy_helper
os.environ["TF_CPP_MIN_LOG_LEVEL"] = "3"
import tensorflow as tf

sys.stdout.reconfigure(encoding="utf-8")
HERE = os.path.dirname(os.path.abspath(__file__))
M = os.path.join(HERE, "dl", "TinyCLIP-ViT-8M-16-Text-3M-YFCC15M")
L, D, H, LAYERS = 32, 256, 4, 3
m = onnx.load(os.path.join(M, "text.onnx"))
init = {t.name: numpy_helper.to_array(t) for t in m.graph.initializer}
mm = {n.name: n.input[1] for n in m.graph.node if n.op_type == "MatMul" and n.input[1] in init}


def W(layer, part):
    return init[mm["/text_model/encoder/layers.%d/%s/MatMul" % (layer, part)]].astype(np.float32)


def B(name):
    return init[name].astype(np.float32)


pos = init["text_model.embeddings.position_embedding.weight"][:L].astype(np.float32)
mask = np.triu(np.full((L, L), -1e9, np.float32), 1)


def ln(x, g, b):
    mu = tf.reduce_mean(x, -1, keepdims=True)
    var = tf.reduce_mean(tf.square(x - mu), -1, keepdims=True)
    return (x - mu) / tf.sqrt(var + 1e-5) * g + b


@tf.function(input_signature=[tf.TensorSpec([1, L, D], tf.float32, name="embeds")])
def encode(embeds):
    x = embeds + pos[None]
    hd = D // H
    for i in range(LAYERS):
        p = "text_model.encoder.layers.%d." % i
        h = ln(x, B(p + "layer_norm1.weight"), B(p + "layer_norm1.bias"))
        q = (tf.matmul(h, W(i, "self_attn/q_proj")) + B(p + "self_attn.q_proj.bias")) * (hd ** -0.5)
        k = tf.matmul(h, W(i, "self_attn/k_proj")) + B(p + "self_attn.k_proj.bias")
        v = tf.matmul(h, W(i, "self_attn/v_proj")) + B(p + "self_attn.v_proj.bias")
        q = tf.transpose(tf.reshape(q, [1, L, H, hd]), [0, 2, 1, 3])
        k = tf.transpose(tf.reshape(k, [1, L, H, hd]), [0, 2, 1, 3])
        v = tf.transpose(tf.reshape(v, [1, L, H, hd]), [0, 2, 1, 3])
        a = tf.nn.softmax(tf.matmul(q, k, transpose_b=True) + mask, -1)
        o = tf.reshape(tf.transpose(tf.matmul(a, v), [0, 2, 1, 3]), [1, L, D])
        x = x + tf.matmul(o, W(i, "self_attn/out_proj")) + B(p + "self_attn.out_proj.bias")
        h = ln(x, B(p + "layer_norm2.weight"), B(p + "layer_norm2.bias"))
        h = tf.nn.gelu(tf.matmul(h, W(i, "mlp/fc1")) + B(p + "mlp.fc1.bias"), approximate=False)
        x = x + tf.matmul(h, W(i, "mlp/fc2")) + B(p + "mlp.fc2.bias")
    return tf.identity(ln(x, B("text_model.final_layer_norm.weight"), B("text_model.final_layer_norm.bias")), name="hidden")


conv = tf.lite.TFLiteConverter.from_concrete_functions([encode.get_concrete_function()], encode)
conv.optimizations = [tf.lite.Optimize.DEFAULT]
data = conv.convert()
out = os.path.join(HERE, "out", "text.tflite")
open(out, "wb").write(data)
print("text.tflite", len(data), "bytes")
