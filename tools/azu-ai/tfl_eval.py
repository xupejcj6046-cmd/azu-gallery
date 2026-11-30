import glob, os, sys, time
import numpy as np
os.environ["TF_CPP_MIN_LOG_LEVEL"] = "3"
import tensorflow as tf
from clip_pc import HERE, load_image
sys.stdout.reconfigure(encoding="utf-8")
base = np.load(os.path.join(HERE, "dl", "TinyCLIP-ViT-8M-16-Text-3M-YFCC15M", "img_fp32.npy"))
files = sorted(glob.glob(os.path.join(HERE, "img", "*.jpg")))
arrays = [load_image(f) for f in files]
for path in sys.argv[1:]:
    it = tf.lite.Interpreter(model_path=path, num_threads=4)
    it.allocate_tensors()
    i0, o0 = it.get_input_details()[0], it.get_output_details()[0]
    nhwc = i0["shape"][-1] == 3
    out = []
    t0 = time.time()
    for a in arrays:
        x = a.transpose(1, 2, 0)[None] if nhwc else a[None]
        it.set_tensor(i0["index"], x.astype(np.float32)); it.invoke()
        e = it.get_tensor(o0["index"])[0]; out.append(e / np.linalg.norm(e))
    dt = (time.time() - t0) / len(arrays)
    cos = (base * np.stack(out)).sum(1)
    print("%-50s 輸入 %s  %.0f ms/張  跟原版相似度 平均 %.4f 最低 %.4f" % (path[-48:], list(i0["shape"]), dt * 1000, cos.mean(), cos.min()))
    np.save(path + ".npy", np.stack(out))
