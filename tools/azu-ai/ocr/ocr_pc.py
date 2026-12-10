# 在電腦上跑跟手機（AzuOcr.kt）同一套讀字流程，量字元正確率、搜尋命中率、每張耗時。
# 用法：
#   python -I ocr_pc.py run <模型資料夾（convert.py 的 out/）> <測試圖資料夾> <結果.tsv>
#       讀每張圖，把讀到的字（每段一行）寫進結果檔：檔名 \t 毫秒 \t 段1 | 段2 …
#   python -I ocr_pc.py score <模型資料夾> <測試圖資料夾> <結果.tsv> [cross]
#       用 truth.tsv、queries.tsv 打分數（手機上讀出來的結果檔也可以拿來打分數）。
#       cross：搜尋時允許跨段比對（預設只在同一段裡比）
#
# 跟手機一樣的步驟：
#   1. 縮圖：總像素最多 600 萬，不放大
#   2. 找字：一般的圖整張縮到 640 以內；長條圖（長邊是短邊 2 倍以上）短邊縮到 480，沿長邊切成好幾格（最多 12 格）
#   3. 機率 > 0.3 的點連成一塊一塊（8 連通），平均機率 ≥ 0.6、短邊 ≥ 3 的才算字框，往外擴一圈
#   4. 每個字框從縮圖上裁下來，高是寬 1.5 倍以上的當直排、轉 90 度；高縮到 48，寬超過 480 的從字跟字的空隙切開
#   5. 認字：每格取機率最高的字、去掉重複和空白；平均信心 ≥ 0.5 才留
import math
import os
import sys
import time
import unicodedata

import numpy as np
from PIL import Image, ImageOps

sys.stdout.reconfigure(encoding="utf-8")  # 用 python -I 跑時不吃 PYTHONIOENCODING

MAX_PIXELS = 6_000_000
DET = 640
STRIP_RATIO = 2.0
MAX_TILES = 12
BIN_THRESH = 0.3
BOX_THRESH = 0.6
UNCLIP = 1.5
MIN_SIDE = 3
REC_H = 48
REC_W = 480
VERTICAL = 1.5
MIN_CONF = 0.5
MERGE = 0.3      # 重疊佔小框的比例超過這個就合併
SQUARISH = 2.5   # 寬不到高的 2.5 倍＝「不是明顯的橫排」，要試直排切欄
SURE = 0.85      # 橫著認的信心到這裡就不用再試直排
INK = 64         # 灰階跟背景差這麼多才算「有墨」
MEAN = np.array([0.485, 0.456, 0.406], np.float32)
STD = np.array([0.229, 0.224, 0.225], np.float32)


# ---------------------------------------------------------------- 正規化、比對（跟 AzuOcrText.kt 一樣）

def load_t2s(model_dir):
    m = {}
    with open(os.path.join(model_dir, "azu_ocr_t2s.txt"), encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if len(line) == 2:
                m[line[0]] = line[1]
    return m


def normalize(text, t2s):
    """全形轉半形（NFKC）、小寫、繁轉簡、只留字母和數字"""
    s = unicodedata.normalize("NFKC", text).lower()
    return "".join(t2s.get(c, c) for c in s if c.isalnum())


def matches(query_norm, lines_norm, cross):
    if not query_norm:
        return False
    if len(query_norm) == 1 and query_norm.isascii():
        return False
    if any(query_norm in l for l in lines_norm):
        return True
    if cross:
        return query_norm in "".join(lines_norm)
    # 一句話被拆成上下兩段（換行）：相鄰的兩段接起來也比
    return any(query_norm in a + b for a, b in zip(lines_norm, lines_norm[1:]))


# ---------------------------------------------------------------- 讀字流程

class Runner:
    def __init__(self, path, threads=4):
        from ai_edge_litert.interpreter import Interpreter
        self.i = Interpreter(model_path=path, num_threads=threads)
        self.i.allocate_tensors()
        self.inp = self.i.get_input_details()[0]
        self.out = self.i.get_output_details()[0]

    def __call__(self, x):
        self.i.set_tensor(self.inp["index"], x[None].astype(np.float32))
        self.i.invoke()
        return self.i.get_tensor(self.out["index"])[0]


def load_source(path):
    img = ImageOps.exif_transpose(Image.open(path))
    if img.mode in ("RGBA", "LA", "PA") or (img.mode == "P" and "transparency" in img.info):
        # 透明的地方墊白底（跟手機一樣；去背的貼圖、黑字才看得到）
        rgba = img.convert("RGBA")
        img = Image.new("RGB", rgba.size, "white")
        img.paste(rgba, mask=rgba.split()[3])
    else:
        img = img.convert("RGB")
    w, h = img.size
    r = min(1.0, math.sqrt(MAX_PIXELS / (w * h)))
    if r < 1.0:
        img = img.resize((max(1, round(w * r)), max(1, round(h * r))), Image.BILINEAR)
    return img


def det_layout(w, h):
    """找字的縮放比例、縮完的大小、每一格的左上角"""
    long_, short = max(w, h), min(w, h)
    if long_ >= short * STRIP_RATIO:
        s = min(1.0, DET * 0.75 / short)
    else:
        s = min(1.0, DET / long_)
    step = DET - DET // 6
    while True:
        sw, sh = max(1, round(w * s)), max(1, round(h * s))
        xs = starts(sw, step)
        ys = starts(sh, step)
        if len(xs) * len(ys) <= MAX_TILES:
            return s, sw, sh, xs, ys
        s *= 0.9


def starts(size, step):
    if size <= DET:
        return [0]
    out = list(range(0, size - DET, step))
    out.append(size - DET)
    return out


def components(mask):
    """8 連通的區塊：回傳 [(x0, y0, x1, y1, 像素座標陣列)]（x1、y1 不含）"""
    import cv2
    n, lab, stats, _ = cv2.connectedComponentsWithStats(mask.astype(np.uint8), connectivity=8)
    out = []
    for k in range(1, n):
        x, y, bw, bh = stats[k, 0], stats[k, 1], stats[k, 2], stats[k, 3]
        out.append((x, y, x + bw, y + bh, lab[y:y + bh, x:x + bw] == k))
    return out


def detect(det, img):
    w, h = img.size
    s, sw, sh, xs, ys = det_layout(w, h)
    small = np.asarray(img.resize((sw, sh), Image.BILINEAR), np.float32) / 255.0
    norm = (small[:, :, ::-1] - MEAN) / STD  # BGR（PaddleOCR 的習慣）
    prob = np.zeros((sh, sw), np.float32)

    def core(vs, i, size):  # 重疊的地方：每個點用離格子邊緣比較遠的那一格的結果
        a = 0 if i == 0 else (vs[i] + vs[i - 1] + DET) // 2
        b = size if i == len(vs) - 1 else (vs[i] + DET + vs[i + 1]) // 2
        return a, min(b, size)

    for yi, y0 in enumerate(ys):
        for xi, x0 in enumerate(xs):
            tile = np.zeros((DET, DET, 3), np.float32)
            part = norm[y0:y0 + DET, x0:x0 + DET]
            tile[:part.shape[0], :part.shape[1]] = part
            out = np.asarray(det(tile)).reshape(DET, DET)
            ya, yb = core(ys, yi, sh)
            xa, xb = core(xs, xi, sw)
            prob[ya:yb, xa:xb] = out[ya - y0:yb - y0, xa - x0:xb - x0]
    raw = []
    for x0, y0, x1, y1, m in components(prob > BIN_THRESH):
        if min(x1 - x0, y1 - y0) < MIN_SIDE:
            continue
        if float(prob[y0:y1, x0:x1][m].mean()) < BOX_THRESH:
            continue
        raw.append((x0, y0, x1, y1))
    boxes = []
    for x0, y0, x1, y1 in merge_overlapping(raw):
        bw, bh = x1 - x0, y1 - y0
        d = bw * bh * UNCLIP / (2 * (bw + bh))  # 往外擴（跟 DB 一樣用面積和周長算）
        boxes.append((max(0.0, (x0 - d) / s), max(0.0, (y0 - d) / s), min(float(w), (x1 + d) / s), min(float(h), (y1 + d) / s)))
    boxes.sort(key=lambda b: (round(b[1] / 20), b[0]))
    return boxes


def merge_overlapping(boxes):
    """還沒往外擴的框，重疊很多（重疊的面積佔小的那個框 30% 以上）而且大小差不多（小的至少是大的 1/5）就合成一個：
    漫畫直排常被切成上下兩塊互相疊著。相鄰的兩行、兩欄還沒往外擴時不會疊到；大小差太多的（整張照片被當成一塊）不併。"""
    boxes = [list(b) for b in boxes]
    # 一輪裡每個框把後面能併的都併進來（併完不從頭重來，免得框很多時變很慢），有併到就再來一輪
    changed = True
    while changed:
        changed = False
        i = 0
        while i < len(boxes):
            j = i + 1
            while j < len(boxes):
                a, b = boxes[i], boxes[j]
                iw = min(a[2], b[2]) - max(a[0], b[0])
                ih = min(a[3], b[3]) - max(a[1], b[1])
                if iw > 0 and ih > 0:
                    aa = (a[2] - a[0]) * (a[3] - a[1])
                    ba = (b[2] - b[0]) * (b[3] - b[1])
                    if iw * ih >= MERGE * min(aa, ba) and min(aa, ba) * 5 >= max(aa, ba):
                        boxes[i] = [min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3])]
                        del boxes[j]
                        changed = True
                        continue
                j += 1
            i += 1
    return [tuple(b) for b in boxes]


def split_points(gray, width):
    """寬超過 REC_W 的一行：在每段的後 1/4 找最「空」的一欄切開（字跟字的空隙）"""
    cuts = [0]
    col_std = gray.std(axis=0)
    while width - cuts[-1] > REC_W:
        a = cuts[-1] + REC_W * 3 // 4
        b = cuts[-1] + REC_W
        cuts.append(a + int(np.argmin(col_std[a:b])))
    cuts.append(width)
    return cuts


def rec_line(rec, keys, line):
    """一行（已經縮成高 48 的 RGB 0～1 陣列）→ (字, 平均信心, 字數)。寬超過 REC_W 的從字跟字的空隙切開分段認"""
    tw = line.shape[1]
    cuts = split_points(line.mean(axis=2), tw) if tw > REC_W else [0, tw]
    texts, confs = [], []
    for a, b in zip(cuts, cuts[1:]):
        x = np.zeros((REC_H, REC_W, 3), np.float32)
        x[:, :b - a] = (line[:, a:b] - 0.5) / 0.5
        y = np.asarray(rec(x))
        idx = y.argmax(-1)
        prev = 0
        for t, k in enumerate(idx):
            if k != prev and k != 0:
                texts.append(keys[k] if k < len(keys) else "")
                confs.append(float(y[t, k]))
            prev = k
    return "".join(texts), (float(np.mean(confs)) if confs else 0.0), len(confs)


def to_line(crop, vertical):
    if vertical:
        crop = crop.transpose(Image.ROTATE_90)  # 直排：逆時針轉 90 度，字變成由左到右
    cw, ch = crop.size
    tw = max(1, math.ceil(REC_H * cw / ch))
    return np.asarray(crop.resize((tw, REC_H), Image.BILINEAR), np.float32)[:, :, ::-1] / 255.0


def split_columns(crop):
    """方方的一塊裡如果是好幾行直排（漫畫對話框），用直的空白切成一欄一欄，由右到左。切不出 2 欄以上就回傳空的"""
    g = np.asarray(crop.convert("L"), np.float32)
    h, w = g.shape
    bg = float(np.median(g))
    ink = np.abs(g - bg) > INK
    prof = ink.sum(axis=0)
    filled = prof > max(1, h * 0.02)
    runs = []
    x = 0
    while x < w:
        if filled[x]:
            e = x
            while e < w and filled[e]:
                e += 1
            runs.append([x, e])
            x = e
        else:
            x += 1
    # 很窄的空隙（筆畫中間）不算：併起來
    min_gap = max(2, round(w * 0.03))
    merged = []
    for r in runs:
        if merged and r[0] - merged[-1][1] < min_gap:
            merged[-1][1] = r[1]
        else:
            merged.append(r)
    if not merged:
        return []
    widest = max(e - a for a, e in merged)
    cols = [(a, e) for a, e in merged if e - a >= widest * 0.4]
    if len(cols) < 2:
        return []
    out = []
    for a, e in reversed(cols):
        rows = np.nonzero(ink[:, a:e].any(axis=1))[0]
        if len(rows) == 0:
            continue
        y0, y1 = int(rows[0]), int(rows[-1]) + 1
        m = 2
        out.append(crop.crop((max(0, a - m), max(0, y0 - m), min(w, e + m), min(h, y1 + m))))
    return out


def recognize(rec, keys, img, box):
    """一個字框 → [(字, 信心)]（通常一行；方方的漫畫對話框可能切成好幾欄）"""
    x0, y0, x1, y1 = [int(round(v)) for v in box]
    if x1 - x0 < 2 or y1 - y0 < 2:
        return []
    crop = img.crop((x0, y0, x1, y1))
    cw, ch = crop.size
    if ch >= cw * VERTICAL:
        t, c, _ = rec_line(rec, keys, to_line(crop, True))
        return [(t, c)]
    t, c, n = rec_line(rec, keys, to_line(crop, False))
    if cw < ch * SQUARISH and c < SURE:
        # 不是明顯橫的、也不太有把握：試試看是不是好幾行直排
        cols = split_columns(crop)
        if cols:
            got = [rec_line(rec, keys, to_line(col, col.size[1] >= col.size[0])) for col in cols]
            chars = sum(g[2] for g in got)
            vc = sum(g[1] * g[2] for g in got) / chars if chars else 0.0
            if vc > c:
                return [(g[0], g[1]) for g in got]
    return [(t, c)]


def read_image(det, rec, keys, path):
    img = load_source(path)
    lines = []
    for b in detect(det, img):
        for t, c in recognize(rec, keys, img, b):
            if c >= MIN_CONF and t.strip() and not (len(t.strip()) == 1 and t.strip().isascii()):
                lines.append(t)
    return lines


# ---------------------------------------------------------------- 打分數

def lev(a, b):
    dp = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        prev, dp[0] = dp[0], i
        for j in range(1, len(b) + 1):
            cur = min(dp[j] + 1, dp[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
            prev, dp[j] = dp[j], cur
    return dp[-1]


def best_substring_errors(gt, text):
    """gt 在 text 裡最好的對齊要錯幾個字（近似子字串編輯距離）"""
    if not text:
        return len(gt)
    # 經典的「子字串編輯距離」：開頭、結尾不算錢
    prev = [0] * (len(text) + 1)
    for i in range(1, len(gt) + 1):
        cur = [i] + [0] * len(text)
        for j in range(1, len(text) + 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (gt[i - 1] != text[j - 1]))
        prev = cur
    return min(prev)


def score(model_dir, img_dir, result_path, cross):
    t2s = load_t2s(model_dir)
    truth = {}
    for l in open(os.path.join(img_dir, "truth.tsv"), encoding="utf-8"):
        n, t = l.rstrip("\n").split("\t")
        truth[n] = [x for x in t.split("|") if x]
    results, times = {}, {}
    for l in open(result_path, encoding="utf-8"):
        parts = l.rstrip("\n").split("\t")
        results[parts[0]] = [x for x in (parts[2].split(" | ") if len(parts) > 2 and parts[2] else [])]
        times[parts[0]] = float(parts[1])
    tot = err = 0
    lines_ok = lines_all = 0
    noise = 0
    for n, gts in truth.items():
        got = [normalize(x, t2s) for x in results.get(n, [])]
        full = "".join(got)
        for g in gts:
            ng = normalize(g, t2s)
            if not ng:
                continue
            tot += len(ng)
            err += best_substring_errors(ng, full)
            lines_all += 1
            lines_ok += any(ng in x for x in got) or ng in full
        if not gts:
            noise += len(full)
    print(f"字元正確率 {1 - err / max(1, tot):.4f}（{tot} 字錯 {err}）  整段全對 {lines_ok}/{lines_all}  沒字的圖多讀出 {noise} 個字")
    norm_lines = {n: [normalize(x, t2s) for x in v] for n, v in results.items()}
    want_all = hit = fp = 0
    neg_q = neg_bad = 0
    misses = []
    for l in open(os.path.join(img_dir, "queries.tsv"), encoding="utf-8"):
        q, e = l.rstrip("\n").split("\t")
        expect = set(x for x in e.split(",") if x)
        nq = normalize(q, t2s)
        found = {n for n, ls in norm_lines.items() if matches(nq, ls, cross)}
        want_all += len(expect)
        hit += len(found & expect)
        fp += len(found - expect)
        if not expect:
            neg_q += 1
            neg_bad += bool(found)
        if expect - found or found - expect:
            misses.append(f"  {q}：漏 {sorted(expect - found)} 多 {sorted(found - expect)}")
    print(f"搜尋命中 {hit}/{want_all}（{hit / max(1, want_all):.1%}）  找到不該找的 {fp} 張  不該有結果的 {neg_q} 個詞裡有 {neg_bad} 個找到東西")
    for m in misses:
        print(m)
    ts = sorted(times.values())
    print(f"每張耗時：平均 {np.mean(ts):.0f} ms、中位數 {np.median(ts):.0f} ms、最久 {ts[-1]:.0f} ms（{len(ts)} 張）")


def main():
    mode, model_dir, img_dir, result_path = sys.argv[1:5]
    if mode == "score":
        score(model_dir, img_dir, result_path, len(sys.argv) > 5 and sys.argv[5] == "cross")
        return
    keys = [l.rstrip("\n") for l in open(os.path.join(model_dir, "ocr_keys.txt"), encoding="utf-8")]
    threads = int(os.environ.get("OCR_THREADS", "2"))
    det = Runner(os.path.join(model_dir, "ocr_det.tflite"), threads)
    rec = Runner(os.path.join(model_dir, "ocr_rec.tflite"), threads)
    names = [l.split("\t")[0] for l in open(os.path.join(img_dir, "truth.tsv"), encoding="utf-8")]
    with open(result_path, "w", encoding="utf-8", newline="\n") as out:
        for n in names:
            t0 = time.perf_counter()
            lines = read_image(det, rec, keys, os.path.join(img_dir, n))
            ms = (time.perf_counter() - t0) * 1000
            out.write(f"{n}\t{ms:.0f}\t{' | '.join(lines)}\n")
            print(f"{n:24s} {ms:6.0f} ms  {' / '.join(lines)[:100]}")


if __name__ == "__main__":
    main()
