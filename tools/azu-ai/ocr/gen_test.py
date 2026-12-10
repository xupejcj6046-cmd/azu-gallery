# 產生讀字（OCR）測試圖：全部用程式自己畫（Windows 內建字型），不用網路上的圖。
# 用法：python gen_test.py <輸出資料夾>
# 產出：圖檔、truth.tsv（檔名 \t 圖上的字，一行一段用 | 隔開）、queries.tsv（搜尋詞 \t 應該找到的檔名，逗號隔開；空的＝一張都不該找到）
import math
import os
import random
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

sys.stdout.reconfigure(encoding="utf-8")  # 用 python -I 跑時不吃 PYTHONIOENCODING

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
F = "C:/Windows/Fonts/"
random.seed(7)
truth = []


def font(name, size, index=0):
    return ImageFont.truetype(F + name, size, index=index)


def photo_bg(w, h, seed, blur=6):
    """假照片：漸層＋色塊＋模糊＋雜訊"""
    r = random.Random(seed)
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)
    c1 = [r.randint(0, 255) for _ in range(3)]
    c2 = [r.randint(0, 255) for _ in range(3)]
    for y in range(h):
        t = y / h
        d.line([(0, y), (w, y)], fill=tuple(int(c1[k] * (1 - t) + c2[k] * t) for k in range(3)))
    for _ in range(14):
        x, y = r.randint(-50, w), r.randint(-50, h)
        s = r.randint(40, max(41, w // 2))
        col = tuple(r.randint(0, 255) for _ in range(3))
        if r.random() < 0.5:
            d.ellipse([x, y, x + s, y + s], fill=col)
        else:
            d.rectangle([x, y, x + s, y + s * 0.7], fill=col)
    img = img.filter(ImageFilter.GaussianBlur(blur))
    px = img.load()
    for _ in range(w * h // 20):
        x, y = r.randrange(w), r.randrange(h)
        p = px[x, y]
        n = r.randint(-25, 25)
        px[x, y] = tuple(max(0, min(255, v + n)) for v in p)
    return img


def outlined(d, xy, text, f, fill="white", stroke="black", sw=4, anchor="mm"):
    d.text(xy, text, font=f, fill=fill, stroke_width=sw, stroke_fill=stroke, anchor=anchor)


def save(img, name, lines, q=None):
    p = os.path.join(out, name)
    if name.endswith(".jpg"):
        img.save(p, quality=q or 85)
    else:
        img.save(p)
    truth.append((name, "|".join(lines)))


def manga_panel(w, h, cols, seed, fnt, step=64, gap=70):
    """漫畫格：網點、速度線、一個直排對話框（由右到左，每行由上到下）"""
    r = random.Random(seed)
    img = Image.new("RGB", (w, h), "white")
    d = ImageDraw.Draw(img)
    d.rectangle([10, 10, w - 10, h - 10], outline="black", width=6)
    for i in range(0, w, 14):
        for j in range(h // 2, h, 14):
            d.ellipse([i, j, i + 4, j + 4], fill=(90, 90, 90))
    for _ in range(30):
        x = r.randint(20, w - 20)
        d.line([(x, 20), (x + r.randint(-40, 40), h // 3)], fill="black", width=2)
    bw = gap * len(cols) + 160
    longest = max(len(c) for c in cols)
    bh = step * longest + 180
    bx, by = w - bw - 40, 40
    d.ellipse([bx, by, bx + bw, by + bh], fill="white", outline="black", width=4)
    x = bx + bw - 80 - 56
    for c in cols:
        y = by + 90
        for ch in c:
            d.text((x, y), ch, font=fnt, fill="black")
            y += step
        x -= gap
    return img


# 1. 繁中梗圖：上下兩行白字黑框
img = photo_bg(800, 800, 1); d = ImageDraw.Draw(img)
outlined(d, (400, 90), "我就是不想上班", font("msjhbd.ttc", 72), sw=5)
outlined(d, (400, 720), "怎樣，不服來咬我", font("msjhbd.ttc", 64), sw=5)
save(img, "meme_zh_01.jpg", ["我就是不想上班", "怎樣，不服來咬我"])

# 2. 英文梗圖：Impact 大寫
img = photo_bg(900, 700, 2); d = ImageDraw.Draw(img)
outlined(d, (450, 80), "WHEN THE CODE WORKS", font("impact.ttf", 76), sw=4)
outlined(d, (450, 630), "BUT YOU DON'T KNOW WHY", font("impact.ttf", 70), sw=4)
save(img, "meme_en_01.jpg", ["WHEN THE CODE WORKS", "BUT YOU DON'T KNOW WHY"])

# 3. 推特截圖風：白底標題＋下方照片
img = Image.new("RGB", (900, 1000), "white"); d = ImageDraw.Draw(img)
d.text((40, 40), "今天的晚餐 Dinner time", font=font("msjh.ttc", 46), fill="black")
d.text((40, 110), "老闆說加班費下個月再發", font=font("msjh.ttc", 46), fill="black")
img.paste(photo_bg(820, 760, 3), (40, 200))
save(img, "tweet_mix_01.png", ["今天的晚餐 Dinner time", "老闆說加班費下個月再發"])

# 4. 漫畫直排（繁中）
img = manga_panel(800, 1100, ["你這傢伙", "到底想怎樣"], 4, font("msjhbd.ttc", 56))
save(img, "manga_zh_v01.png", ["你這傢伙", "到底想怎樣"])

# 5. 漫畫橫排對話框＋擬聲字
img = Image.new("RGB", (900, 700), "white"); d = ImageDraw.Draw(img)
d.rectangle([10, 10, 890, 690], outline="black", width=6)
rr = random.Random(5)
for _ in range(60):
    x1, y1 = rr.randint(20, 880), rr.randint(300, 680)
    d.line([(450, 500), (x1, y1)], fill="black", width=1)
d.rounded_rectangle([60, 60, 620, 230], radius=60, fill="white", outline="black", width=4)
d.text((340, 110), "這次一定要贏！", font=font("msjhbd.ttc", 52), fill="black", anchor="mm")
d.text((340, 180), "大家一起上吧", font=font("msjhbd.ttc", 52), fill="black", anchor="mm")
outlined(d, (700, 420), "轟", font("msjhbd.ttc", 150), fill="black", stroke="white", sw=6)
save(img, "manga_zh_h01.png", ["這次一定要贏！", "大家一起上吧", "轟"])

# 6. 簡體梗圖
img = photo_bg(800, 600, 6); d = ImageDraw.Draw(img)
outlined(d, (400, 80), "我太难了", font("msyhbd.ttc", 80), sw=5)
outlined(d, (400, 530), "打工人打工魂", font("msyhbd.ttc", 64), sw=5)
save(img, "meme_zhs_01.jpg", ["我太难了", "打工人打工魂"])

# 7. 日文漫畫直排
img = manga_panel(800, 1000, ["なんだと", "ふざけるな"], 7, font("YuGothB.ttc", 56))
save(img, "manga_ja_v01.png", ["なんだと", "ふざけるな"])

# 8. 標楷體告示，斜 4 度
img = Image.new("RGB", (1000, 750), (235, 225, 200)); d = ImageDraw.Draw(img)
d.text((80, 80), "本店今日公休", font=font("kaiu.ttf", 90), fill=(160, 20, 20))
d.text((80, 230), "造成不便敬請見諒", font=font("kaiu.ttf", 60), fill=(30, 30, 30))
d.text((80, 330), "營業時間 11:00-21:00", font=font("msjh.ttc", 44), fill=(30, 30, 30))
img = img.rotate(4, expand=True, fillcolor=(80, 80, 80))
save(img, "notice_zh_01.jpg", ["本店今日公休", "造成不便敬請見諒", "營業時間 11:00-21:00"])

# 9. 深色聊天截圖
img = Image.new("RGB", (720, 1280), (24, 24, 28)); d = ImageDraw.Draw(img)
msgs = [("left", "你明天要去看電影嗎"), ("right", "好啊幾點"), ("left", "晚上七點半在信義威秀"), ("right", "OK 不見不散")]
y = 120
for side, m in msgs:
    f = font("msjh.ttc", 36)
    tw = d.textlength(m, font=f)
    x = 40 if side == "left" else 680 - tw - 40
    d.rounded_rectangle([x - 20, y - 16, x + tw + 20, y + 56], radius=24, fill=(60, 60, 70) if side == "left" else (40, 120, 220))
    d.text((x, y), m, font=f, fill="white")
    y += 140
save(img, "chat_zh_01.png", [m for _, m in msgs])

# 10. 沒有字的照片
save(photo_bg(800, 600, 10), "photo_notext_01.jpg", [])

# 11. 4000×3000 海報（字只佔一小塊）
img = photo_bg(4000, 3000, 11); d = ImageDraw.Draw(img)
d.rectangle([1200, 900, 2800, 2100], fill=(250, 250, 245))
d.text((2000, 1250), "社團招生中", font=font("msjhbd.ttc", 200), fill=(20, 60, 160), anchor="mm")
d.text((2000, 1600), "動漫研究社 歡迎加入", font=font("msjh.ttc", 140), fill=(20, 20, 20), anchor="mm")
save(img, "poster_zh_big.jpg", ["社團招生中", "動漫研究社 歡迎加入"])

# 12. 長條漫畫 720×3600
strip = Image.new("RGB", (720, 3600), "white")
wl = [["早安", "今天天氣真好"], ["咦", "我的便當呢"], ["是誰偷吃了", "我的便當"]]
for k in range(3):
    strip.paste(manga_panel(720, 1200, wl[k], 20 + k, font("msjhbd.ttc", 50)), (0, k * 1200))
save(strip, "webtoon_zh_01.png", [x for l in wl for x in l])

# ---- 12/10 新增 ----

# 13. 英文梗圖：上面白條黑字（新式梗圖）
img = Image.new("RGB", (900, 900), "white"); d = ImageDraw.Draw(img)
d.text((30, 30), "me: I'll sleep early tonight", font=font("arial.ttf", 46), fill="black")
d.text((30, 95), "also me at 3am:", font=font("arial.ttf", 46), fill="black")
img.paste(photo_bg(840, 700, 13), (30, 170))
save(img, "meme_en_02.png", ["me: I'll sleep early tonight", "also me at 3am:"])

# 14. 影片截圖風：底下黃色字幕（1280×720）
img = photo_bg(1280, 720, 14, blur=3); d = ImageDraw.Draw(img)
outlined(d, (640, 650), "你是不是又偷吃我的布丁", font("msjhbd.ttc", 50), fill=(255, 230, 0), stroke="black", sw=3)
save(img, "subtitle_zh_01.jpg", ["你是不是又偷吃我的布丁"])

# 15. 漫畫直排（細明體，兩個對話框）
img = manga_panel(900, 1200, ["別小看", "我們的", "友情啊"], 15, font("mingliu.ttc", 60), step=68, gap=76)
d = ImageDraw.Draw(img)
d.ellipse([60, 620, 380, 1100], fill="white", outline="black", width=4)
x = 250
for col in ["真的假的", "太扯了"]:
    yy = 700
    for ch in col:
        d.text((x, yy), ch, font=font("mingliu.ttc", 56), fill="black")
        yy += 64
    x -= 72
save(img, "manga_zh_v02.png", ["別小看", "我們的", "友情啊", "真的假的", "太扯了"])

# 16. 日文漫畫橫排＋片假名擬聲字
img = Image.new("RGB", (900, 800), "white"); d = ImageDraw.Draw(img)
d.rectangle([10, 10, 890, 790], outline="black", width=6)
for i in range(20, 880, 10):
    d.line([(i, 420), (i + 30, 780)], fill=(120, 120, 120), width=1)
d.rounded_rectangle([50, 50, 650, 220], radius=50, fill="white", outline="black", width=4)
d.text((350, 105), "いくぞ、みんな！", font=font("YuGothB.ttc", 54), fill="black", anchor="mm")
d.text((350, 175), "負けられない", font=font("YuGothB.ttc", 54), fill="black", anchor="mm")
outlined(d, (620, 520), "ドドド", font("YuGothB.ttc", 120), fill="black", stroke="white", sw=6)
save(img, "manga_ja_h01.png", ["いくぞ、みんな！", "負けられない", "ドドド"])

# 17. 手機設定畫面截圖（1080×2400，小字多行）
img = Image.new("RGB", (1080, 2400), (246, 246, 248)); d = ImageDraw.Draw(img)
d.text((60, 120), "設定", font=font("msjhbd.ttc", 72), fill="black")
items = [("Wi-Fi", "已連線"), ("藍牙", "開啟"), ("顯示與亮度", ""), ("電池", "剩餘 76%"), ("通知與狀態列", ""), ("隱私權", "")]
yy = 300
for a, b in items:
    d.rounded_rectangle([40, yy, 1040, yy + 150], radius=30, fill="white")
    d.text((90, yy + 48), a, font=font("msjh.ttc", 46), fill="black")
    if b:
        d.text((1000, yy + 52), b, font=font("msjh.ttc", 40), fill=(120, 120, 120), anchor="ra")
    yy += 180
save(img, "screenshot_settings.png", [x for a, b in items for x in (a, b) if x] + ["設定"])

# 18. 淺色聊天截圖（1080×2340，有時間）
img = Image.new("RGB", (1080, 2340), (200, 215, 235)); d = ImageDraw.Draw(img)
d.rectangle([0, 0, 1080, 200], fill=(40, 50, 70))
d.text((80, 80), "阿明", font=font("msjhbd.ttc", 56), fill="white")
chat = [("left", "週末要不要去爬山"), ("right", "好啊順便吃燒肉"), ("left", "那就禮拜六早上八點"), ("right", "記得帶雨衣")]
yy = 320
for side, m in chat:
    f = font("msjh.ttc", 50)
    tw = d.textlength(m, font=f)
    x = 70 if side == "left" else 1010 - tw
    d.rounded_rectangle([x - 30, yy - 24, x + tw + 30, yy + 80], radius=36, fill="white" if side == "left" else (140, 230, 120))
    d.text((x, yy), m, font=f, fill="black")
    tx = x + tw + 50 if side == "left" else x - 150
    d.text((tx, yy + 40), "下午 3:12", font=font("msjh.ttc", 28), fill=(90, 90, 90))
    yy += 220
save(img, "chat_zh_02.png", ["阿明"] + [m for _, m in chat])

# 19. 新聞截圖（標題＋內文，細明體）
img = Image.new("RGB", (1080, 1400), "white"); d = ImageDraw.Draw(img)
d.text((60, 60), "颱風明天登陸", font=font("msjhbd.ttc", 80), fill="black")
d.text((60, 190), "北部停班停課", font=font("msjhbd.ttc", 64), fill=(180, 20, 20))
img.paste(photo_bg(960, 600, 19), (60, 300))
body = ["中央氣象署表示颱風將於明天", "清晨在東部沿海登陸請民眾", "做好防颱準備"]
for i, t in enumerate(body):
    d.text((60, 960 + i * 80), t, font=font("mingliu.ttc", 52), fill=(40, 40, 40))
save(img, "news_zh_01.png", ["颱風明天登陸", "北部停班停課"] + body)

# 20. 收據（窄長、很多數字）
img = Image.new("RGB", (600, 1300), (252, 252, 248)); d = ImageDraw.Draw(img)
lines = ["統一發票", "113年11-12月", "珍珠奶茶 2 杯", "雞排 1 份", "合計 NT$ 205", "謝謝光臨"]
for i, t in enumerate(lines):
    d.text((300, 120 + i * 170), t, font=font("msjh.ttc", 52 if i else 72), fill="black", anchor="mm")
img = img.filter(ImageFilter.GaussianBlur(0.8))
save(img, "receipt_zh_01.jpg", lines)

# 21、22. 沒有字的照片（一般、條紋花紋＝容易被當成字的）
save(photo_bg(1200, 900, 21, blur=2), "photo_notext_02.jpg", [])
img = Image.new("RGB", (900, 900), (230, 220, 200)); d = ImageDraw.Draw(img)
rr = random.Random(22)
for i in range(0, 900, 18):
    d.line([(0, i), (900, i + rr.randint(-30, 30))], fill=(90, 70, 50), width=rr.randint(2, 6))
for _ in range(40):
    x, y = rr.randint(0, 900), rr.randint(0, 900)
    d.ellipse([x, y, x + 20, y + 20], outline=(40, 40, 40), width=3)
save(img.filter(ImageFilter.GaussianBlur(1)), "photo_notext_03.jpg", [])

# 23. 動畫截圖風：白字黑框字幕（1920×1080）
img = photo_bg(1920, 1080, 23, blur=4); d = ImageDraw.Draw(img)
outlined(d, (960, 960), "我一定會回來的", font("msjhbd.ttc", 72), fill="white", stroke="black", sw=4)
save(img, "anime_sub_01.jpg", ["我一定會回來的"])

# 24. 簡體聊天截圖
img = Image.new("RGB", (1080, 1800), (237, 237, 237)); d = ImageDraw.Draw(img)
chat = [("left", "今晚吃火锅吗"), ("right", "我请客"), ("left", "老板大气")]
yy = 200
for side, m in chat:
    f = font("msyh.ttc", 52)
    tw = d.textlength(m, font=f)
    x = 70 if side == "left" else 1010 - tw
    d.rounded_rectangle([x - 30, yy - 24, x + tw + 30, yy + 84], radius=20, fill="white" if side == "left" else (149, 236, 105))
    d.text((x, yy), m, font=f, fill="black")
    yy += 220
save(img, "chat_zhs_01.png", [m for _, m in chat])

# 25. 英文推文截圖（深色）
img = Image.new("RGB", (1080, 900), (16, 20, 24)); d = ImageDraw.Draw(img)
d.text((60, 60), "Pixel Cat @pixelcat", font=font("arialbd.ttf", 44), fill="white")
d.text((60, 160), "Monday again? Seriously?", font=font("arial.ttf", 52), fill="white")
d.text((60, 240), "Coffee is my only friend", font=font("arial.ttf", 52), fill="white")
d.text((60, 780), "8:15 AM", font=font("arial.ttf", 36), fill=(130, 140, 150))
save(img, "tweet_en_01.png", ["Pixel Cat @pixelcat", "Monday again? Seriously?", "Coffee is my only friend", "8:15 AM"])

# 26. 長條漫畫 720×4800（直排）
strip = Image.new("RGB", (720, 4800), "white")
wl2 = [["新學期", "開始了"], ["作業", "寫完了嗎"], ["還沒", "完蛋了"], ["明天", "再說吧"]]
for k in range(4):
    strip.paste(manga_panel(720, 1200, wl2[k], 40 + k, font("msjhbd.ttc", 50)), (0, k * 1200))
save(strip, "webtoon_zh_02.png", [x for l in wl2 for x in l])

with open(os.path.join(out, "truth.tsv"), "w", encoding="utf-8", newline="\n") as fp:
    for n, t in truth:
        fp.write(f"{n}\t{t}\n")

# 搜尋詞：使用者可能打的樣子（繁簡互打、大小寫、標點、只打一部分）
queries = [
    ("不想上班", "meme_zh_01.jpg"),
    ("不服來咬我", "meme_zh_01.jpg"),
    ("code works", "meme_en_01.jpg"),
    ("don't know why", "meme_en_01.jpg"),
    ("加班費", "tweet_mix_01.png"),
    ("dinner", "tweet_mix_01.png"),
    ("到底想怎樣", "manga_zh_v01.png"),
    ("你這傢伙", "manga_zh_v01.png"),
    ("一定要贏", "manga_zh_h01.png"),
    ("太難了", "meme_zhs_01.jpg"),  # 打繁體找簡體圖
    ("打工魂", "meme_zhs_01.jpg"),
    ("ふざけるな", "manga_ja_v01.png"),
    ("今日公休", "notice_zh_01.jpg"),
    ("敬請見諒", "notice_zh_01.jpg"),
    ("看電影", "chat_zh_01.png"),
    ("信義威秀", "chat_zh_01.png"),
    ("社團招生", "poster_zh_big.jpg"),
    ("動漫研究社", "poster_zh_big.jpg"),
    ("便當", "webtoon_zh_01.png"),
    ("偷吃", "webtoon_zh_01.png,subtitle_zh_01.jpg"),
    ("sleep early", "meme_en_02.png"),
    ("3am", "meme_en_02.png"),
    ("布丁", "subtitle_zh_01.jpg"),
    ("友情", "manga_zh_v02.png"),
    ("真的假的", "manga_zh_v02.png"),
    ("負けられない", "manga_ja_h01.png"),
    ("ドドド", "manga_ja_h01.png"),
    ("藍牙", "screenshot_settings.png"),
    ("wifi", "screenshot_settings.png"),  # 打的時候沒加減號
    ("爬山", "chat_zh_02.png"),
    ("燒肉", "chat_zh_02.png"),
    ("停班停課", "news_zh_01.png"),
    ("颱風", "news_zh_01.png"),
    ("珍珠奶茶", "receipt_zh_01.jpg"),
    ("統一發票", "receipt_zh_01.jpg"),
    ("會回來", "anime_sub_01.jpg"),
    ("火鍋", "chat_zhs_01.png"),  # 打繁體找簡體圖
    ("老闆大氣", "chat_zhs_01.png"),
    ("MONDAY", "tweet_en_01.png"),
    ("coffee", "tweet_en_01.png"),
    ("寫完了嗎", "webtoon_zh_02.png"),
    ("完蛋了", "webtoon_zh_02.png"),
    ("我太难了", "meme_zhs_01.jpg"),  # 打簡體
    ("老板", "tweet_mix_01.png,chat_zhs_01.png"),  # 簡體「老板」＝繁體「老闆」
    # 不該找到任何一張的
    ("下班", ""),
    ("火車站", ""),
    ("生日快樂", ""),
    ("hello world", ""),
    ("便利商店", ""),
    ("颱風假", ""),
    ("星期天", ""),
    ("冰淇淋", ""),
    ("dog", ""),
    ("吃飯", ""),
]
with open(os.path.join(out, "queries.tsv"), "w", encoding="utf-8", newline="\n") as fp:
    for q, e in queries:
        fp.write(f"{q}\t{e}\n")
print(len(truth), "張圖，", len(queries), "個搜尋詞")
