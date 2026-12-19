#!/usr/bin/env python3
"""Muse Phone Agent v4 — 5 built-in theme previews (home + chat each).
PIL precise rendering, Noto Sans CJK SC (TTC index 2), supersampled x2.
Themes: liquid-glass dark / Miuix-Monet light / Material You minimal /
AMOLED pure black / wallpaper-tinted custom background.
Adjustables (for real app): corner radius, blur strength, accent color.
"""
from PIL import Image, ImageDraw, ImageFilter, ImageFont
import math, os

S = 2
W, H = 390, 844
REG = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
BOLD = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
_cache = {}
def f(sz, bold=False):
    k = (sz, bold)
    if k not in _cache:
        _cache[k] = ImageFont.truetype(BOLD if bold else REG, int(sz * S), index=2)
    return _cache[k]

def lerp(a, b, t): return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

# ---------------------------------------------------------------- themes
THEMES = [
 dict(id="1-liquid-glass-dark", name="① 液态玻璃 · 深色", sub="LSPosed/SukiSU 式克制玻璃",
      kind="glass", bg_top=(16,20,38), bg_bot=(8,10,22),
      blobs=[(0.9,-0.05,0.62,(109,84,246),0.50),(-0.15,0.32,0.55,(0,150,199),0.34),(0.95,1.02,0.6,(214,84,150),0.26)],
      card_alpha=34, card_tint=(255,255,255), outline=(255,255,255,64), highlight=105,
      text=(244,246,255), sub_text=(168,178,208), faint=(120,130,165),
      accent=(124,102,250), accent2=(0,180,216), on_accent=(255,255,255),
      ok=(52,227,154), nav="float", radius=26, shadow=0, chip=(255,255,255,26)),
 dict(id="2-miuix-monet-light", name="② Miuix / Monet · 浅色", sub="HyperOS 式动态取色 · 大圆角",
      kind="solid", bg_top=(243,240,251), bg_bot=(233,230,248), blobs=[],
      card=(255,255,255), outline=(120,100,200,26), highlight=0,
      text=(28,26,40), sub_text=(110,105,135), faint=(155,150,175),
      accent=(103,80,220), accent2=(150,110,255), on_accent=(255,255,255),
      ok=(22,163,110), nav="float", radius=28, shadow=70, chip=(103,80,220,22)),
 dict(id="3-material-you", name="③ Material You · 极简纯净", sub="色调容器 · 无阴影 · 药丸指示器",
      kind="solid", bg_top=(250,248,255), bg_bot=(250,248,255), blobs=[],
      card=(240,236,250), outline=(0,0,0,0), highlight=0,
      text=(29,27,36), sub_text=(105,100,120), faint=(150,145,165),
      accent=(88,72,196), accent2=(88,72,196), on_accent=(255,255,255),
      ok=(20,140,95), nav="bar", radius=24, shadow=0, chip=(88,72,196,26)),
 dict(id="4-amoled-black", name="④ AMOLED · 纯黑", sub="纯黑省电 · 发丝描边 · 微光状态",
      kind="solid", bg_top=(0,0,0), bg_bot=(0,0,0), blobs=[],
      card=(13,13,17), outline=(255,255,255,34), highlight=0,
      text=(245,245,248), sub_text=(150,150,162), faint=(105,105,118),
      accent=(139,120,255), accent2=(64,224,190), on_accent=(255,255,255),
      ok=(64,224,170), nav="float", radius=24, shadow=0, chip=(255,255,255,18)),
 dict(id="5-wallpaper-tint", name="⑤ 壁纸取色 · 自定义背景", sub="壁纸作底 · 强调色随壁纸提取",
      kind="wallpaper", bg_top=(38,16,54), bg_bot=(12,10,34),
      blobs=[(0.82,0.02,0.58,(255,138,76),0.62),(0.05,0.30,0.55,(236,72,153),0.46),
             (0.9,0.95,0.62,(124,58,237),0.5),(0.1,1.0,0.5,(14,116,233),0.4)],
      card_alpha=30, card_tint=(20,12,34), outline=(255,255,255,72), highlight=120,
      text=(255,248,244), sub_text=(232,205,205), faint=(196,168,180),
      accent=(255,138,76), accent2=(236,72,153), on_accent=(255,255,255),
      ok=(74,240,180), nav="float", radius=26, shadow=0, chip=(255,255,255,30)),
]

# ---------------------------------------------------------------- canvas
def background(t):
    sw, sh = W // 4, H // 4
    img = Image.new("RGB", (sw, sh))
    px = img.load()
    for y in range(sh):
        for x in range(sw):
            u, v = x / sw, y / sh
            r, g, b = lerp(t["bg_top"], t["bg_bot"], v)
            for cx, cy, rad, col, a in t["blobs"]:
                d = math.hypot(u - cx, (v - cy) * 1.55)
                w = max(0.0, 1 - d / rad) ** 2 * a
                r += (col[0] - r) * w; g += (col[1] - g) * w; b += (col[2] - b) * w
            px[x, y] = (int(r), int(g), int(b))
    img = img.resize((W * S, H * S), Image.BILINEAR)
    if t["blobs"]:
        img = img.filter(ImageFilter.GaussianBlur(6 * S))
    img = img.convert("RGBA")
    if t["kind"] == "wallpaper":  # sun disc + ridge silhouettes = photo feel
        d = ImageDraw.Draw(img, "RGBA")
        cx, cy, r = 330 * S, 120 * S, 30 * S
        for rr, a in [(r * 1.9, 26), (r * 1.45, 40)]:
            d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=(255, 170, 100, a))
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(255, 196, 130, 90))
        for base, amp, col in [(560, 60, (30, 16, 52, 120)), (650, 80, (18, 10, 38, 170))]:
            pts = [(x * S, (base + amp * math.sin(x / 57.0 + base)) * S) for x in range(0, W + 10, 10)]
            d.polygon(pts + [(W * S, H * S), (0, H * S)], fill=col)
        img = img.filter(ImageFilter.GaussianBlur(1.2 * S))
    return img

def card(base, t, box, radius=None):
    radius = t["radius"] if radius is None else radius
    x0, y0, x1, y1 = [int(v * S) for v in box]
    w, h = x1 - x0, y1 - y0
    if t["shadow"]:
        sh = Image.new("RGBA", base.size, (0, 0, 0, 0))
        ImageDraw.Draw(sh).rounded_rectangle([x0, y0 + 5 * S, x1, y1 + 5 * S], radius * S, fill=(90, 70, 160, t["shadow"]))
        base.alpha_composite(sh.filter(ImageFilter.GaussianBlur(9 * S)))
    if t["kind"] in ("glass", "wallpaper"):
        crop = base.crop((x0, y0, x1, y1)).filter(ImageFilter.GaussianBlur(14 * S))
        crop = Image.alpha_composite(crop, Image.new("RGBA", (w, h),
                                     t["card_tint"] + (t["card_alpha"],)))
        mask = Image.new("L", (w, h), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, w - 1, h - 1], radius * S, fill=255)
        base.paste(crop, (x0, y0), mask)
    else:
        ov = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        ImageDraw.Draw(ov).rounded_rectangle([0, 0, w - 1, h - 1], radius * S, fill=t["card"] + (255,))
        base.alpha_composite(ov, (x0, y0))
    d = ImageDraw.Draw(base, "RGBA")
    if t["outline"][3]:
        d.rounded_rectangle([x0, y0, x1 - 1, y1 - 1], radius * S, outline=t["outline"], width=S)
    if t["highlight"]:
        d.line([(x0 + radius * S, y0 + S), (x1 - radius * S, y0 + S)],
               fill=(255, 255, 255, t["highlight"]), width=S)
    return d

def fill_rr(base, box, radius, fill, outline=None):
    x0, y0, x1, y1 = [int(v * S) for v in box]
    ov = Image.new("RGBA", (x1 - x0, y1 - y0), (0, 0, 0, 0))
    ImageDraw.Draw(ov).rounded_rectangle([0, 0, x1 - x0 - 1, y1 - y0 - 1], radius * S,
                                         fill=fill, outline=outline, width=S)
    base.alpha_composite(ov, (x0, y0))
    return ImageDraw.Draw(base, "RGBA")

def grad_rr(base, box, radius, c1, c2):
    x0, y0, x1, y1 = [int(v * S) for v in box]
    w, h = x1 - x0, y1 - y0
    g = Image.new("RGBA", (w, h))
    gd = ImageDraw.Draw(g)
    for i in range(w):
        gd.line([(i, 0), (i, h)], fill=lerp(c1, c2, i / max(w - 1, 1)) + (255,))
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w - 1, h - 1], radius * S, fill=255)
    base.paste(g, (x0, y0), mask)
    return ImageDraw.Draw(base, "RGBA")

def txt(d, xy, s, sz, color, anchor="la", bold=False):
    d.text((xy[0] * S, xy[1] * S), s, font=f(sz, bold), fill=color, anchor=anchor)

# ---------------------------------------------------------------- icons (stroke, 24 grid scaled)
def icon(d, kind, cx, cy, size, color, width=1.9):
    u = size / 24.0; wpx = max(1, int(width * u * S))
    def P(x, y): return ((cx + (x - 12) * u) * S, (cy + (y - 12) * u) * S)
    def line(pts, closed=False):
        pp = [P(x, y) for x, y in pts] + ([P(*pts[0])] if closed else [])
        d.line(pp, fill=color, width=wpx, joint="curve")
    def ell(box, fill=None):
        d.ellipse([P(box[0], box[1]), P(box[2], box[3])], outline=color if fill is None else None,
                  fill=fill, width=wpx)
    def rr(box, r):
        d.rounded_rectangle([P(box[0], box[1]), P(box[2], box[3])], r * u * S, outline=color, width=wpx)
    if kind == "home":
        line([(4, 11), (12, 4), (20, 11)]); line([(6.5, 9.5), (6.5, 20), (17.5, 20), (17.5, 9.5)])
        line([(10, 20), (10, 15), (14, 15), (14, 20)])
    elif kind == "chat":
        rr((3.5, 5, 20.5, 16), 4); line([(8, 16), (8, 20.5), (13, 16)])
        for x in (8.5, 12, 15.5): ell((x - 1, 9.5, x + 1, 11.5), fill=color)
    elif kind == "spark":
        line([(12, 3), (13.8, 9.2), (20, 11), (13.8, 12.8), (12, 19), (10.2, 12.8), (4, 11), (10.2, 9.2)], True)
        line([(19, 16.5), (19.7, 18.8), (22, 19.5), (19.7, 20.2), (19, 22.5), (18.3, 20.2), (16, 19.5), (18.3, 18.8)], True)
    elif kind == "gear":
        ell((8.5, 8.5, 15.5, 15.5))
        for a in range(0, 360, 45):
            x1, y1 = 12 + 6.2 * math.cos(math.radians(a)), 12 + 6.2 * math.sin(math.radians(a))
            x2, y2 = 12 + 8.6 * math.cos(math.radians(a)), 12 + 8.6 * math.sin(math.radians(a))
            line([(x1, y1), (x2, y2)])
    elif kind == "shield":
        line([(12, 3.5), (19, 6), (19, 12), (12, 20.5), (5, 12), (5, 6)], True)
        line([(8.8, 12), (11.2, 14.4), (15.4, 9.8)])
    elif kind == "scan":
        for pts in [[(4, 8), (4, 4), (8, 4)], [(16, 4), (20, 4), (20, 8)],
                    [(20, 16), (20, 20), (16, 20)], [(8, 20), (4, 20), (4, 16)]]:
            line(pts)
        line([(7, 12), (17, 12)])
    elif kind == "layers":
        line([(12, 4), (20.5, 8.5), (12, 13), (3.5, 8.5)], True)
        line([(4.5, 12.5), (12, 16.8), (19.5, 12.5)]); line([(4.5, 16.5), (12, 20.8), (19.5, 16.5)])
    elif kind == "bot":
        rr((5, 8.5, 19, 19), 3.5); line([(12, 8.5), (12, 5)]); ell((10.8, 3.2, 13.2, 5.6), fill=color)
        for x in (9.5, 14.5): ell((x - 1.1, 12.4, x + 1.1, 14.6), fill=color)
        line([(9.5, 17), (14.5, 17)])
    elif kind == "phone":
        rr((7, 3, 17, 21), 2.5); line([(10.5, 18), (13.5, 18)])
    elif kind == "tunnel":
        for r in (4.5, 8):
            d.arc([P(12 - r, 12 - r), P(12 + r, 12 + r)], 200, 340, fill=color, width=wpx)
        ell((10.8, 13.8, 13.2, 16.2), fill=color)
    elif kind == "lock":
        rr((5.5, 10.5, 18.5, 20.5), 2.5)
        d.arc([P(8, 3.5), P(16, 13.5)], 180, 360, fill=color, width=wpx)
        ell((11, 14.2, 13, 16.2), fill=color)
    elif kind == "file":
        line([(6, 3.5), (14, 3.5), (18.5, 8), (18.5, 20.5), (6, 20.5)], True)
        line([(14, 3.5), (14, 8), (18.5, 8)]); line([(9, 13), (15.5, 13)]); line([(9, 16.5), (15.5, 16.5)])
    elif kind == "check":
        line([(5, 12.5), (10, 17.5), (19, 6.5)])
    elif kind == "chev":
        line([(9.5, 5), (16.5, 12), (9.5, 19)])
    elif kind == "back":
        line([(14.5, 5), (7.5, 12), (14.5, 19)])
    elif kind == "plus":
        line([(12, 5), (12, 19)]); line([(5, 12), (19, 12)])
    elif kind == "up":
        line([(12, 19), (12, 6)]); line([(6.5, 11.5), (12, 6), (17.5, 11.5)])
    elif kind == "moon":
        d.arc([P(4.5, 4), P(19.5, 20)], 60, 300, fill=color, width=wpx)
        line([(17.8, 4.6), (12.6, 12), (17.8, 19.4)])

# ---------------------------------------------------------------- chrome
def status_bar(d, t):
    txt(d, (30, 21), "23:41", 14, t["text"], bold=True)
    c = t["text"]
    for i, hh in enumerate([4, 6, 8, 10]):  # signal bars
        x = 288 + i * 5
        d.rounded_rectangle([x * S, (32 - hh) * S, (x + 3) * S, 32 * S], S, fill=c + (255,))
    icon(d, "tunnel", 322, 25, 17, c + (255,), 2.2)
    d.rounded_rectangle([338 * S, 21 * S, 362 * S, 33 * S], 4 * S, outline=c + (160,), width=S)
    d.rounded_rectangle([340 * S, 23 * S, 356 * S, 31 * S], 2 * S, fill=c + (255,))
    d.rectangle([363 * S, 24 * S, 365 * S, 30 * S], fill=c + (160,))

def logo(base, t, x, y, size=46, radius=15):
    grad_rr(base, (x, y, x + size, y + size), radius, t["accent"], t["accent2"])
    d = ImageDraw.Draw(base, "RGBA")
    txt(d, (x + size / 2, y + size / 2), "M", size * 0.46, (255, 255, 255), anchor="mm", bold=True)
    return d

def bottom_nav(base, t, active):
    tabs = [("home", "首页"), ("chat", "频道"), ("spark", "许愿机"), ("gear", "设置")]
    if t["nav"] == "bar":  # Material You tonal bar
        d = fill_rr(base, (0, 758, W, H), 0, t["card"] + (255,))
        for i, (ic, lab) in enumerate(tabs):
            cx = 48.75 + i * 97.5
            if i == active:
                d = fill_rr(base, (cx - 32, 768, cx + 32, 800), 16, t["accent"] + (46,))
            col = t["accent"] if i == active else t["sub_text"]
            icon(d, ic, cx, 784, 23, col + (255,))
            txt(d, (cx, 806), lab, 11.5, col, anchor="ma", bold=(i == active))
        return
    card(base, t, (20, 764, 370, 824), radius=30)
    d = ImageDraw.Draw(base, "RGBA")
    for i, (ic, lab) in enumerate(tabs):
        cx = 20 + 87.5 * i + 43.75
        if i == active:
            d = fill_rr(base, (cx - 35, 771, cx + 35, 817), 23,
                        t["accent"] + (255,) if t["kind"] == "solid" and t["shadow"] else (255, 255, 255, 36))
            col = (255, 255, 255) if (t["kind"] == "solid" and t["shadow"]) else t["text"]
        else:
            col = t["sub_text"]
        icon(d, ic, cx, 788, 22, col + (255,))
        txt(d, (cx, 801), lab, 11, col, anchor="ma", bold=(i == active))

def pill(base, t, x, y, s, fg, bg):
    d = ImageDraw.Draw(base, "RGBA")
    w = d.textlength(s, font=f(11.5, True)) / S + 24
    d = fill_rr(base, (x, y, x + w, y + 24), 12, bg)
    txt(d, (x + w / 2, y + 12), s, 11.5, fg, anchor="mm", bold=True)
    return w

def switch(base, t, x, y, on=True):
    d = fill_rr(base, (x, y, x + 50, y + 30), 15,
                t["accent"] + (255,) if on else t["chip"])
    cx = x + 35 if on else x + 15
    d.ellipse([(cx - 11) * S, (y + 4) * S, (cx + 11) * S, (y + 26) * S], fill=(255, 255, 255, 255))
    if on: icon(d, "check", cx, y + 15, 13, t["accent"] + (255,), 2.6)

def list_row(base, t, y, ic, label, val=None, sw=None, divider=True):
    d = fill_rr(base, (40, y, 76, y + 36), 12, t["chip"])
    icon(d, ic, 58, y + 18, 21, t["accent"] + (255,))
    txt(d, (90, y + 18), label, 15, t["text"], anchor="lm")
    if sw is not None:
        switch(base, t, 300, y + 3, sw); d = ImageDraw.Draw(base, "RGBA")
    elif val:
        txt(d, (330, y + 18), val, 13.5, t["sub_text"], anchor="rm")
        icon(d, "chev", 344, y + 18, 16, t["faint"] + (255,))
    if divider:
        d.line([(90 * S, (y + 48) * S), (350 * S, (y + 48) * S)],
               fill=t["sub_text"] + (34,), width=S)

# ---------------------------------------------------------------- screens
def screen_home(t):
    img = background(t); d = ImageDraw.Draw(img, "RGBA"); status_bar(d, t)
    logo(img, t, 20, 54)
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (80, 56), "Muse 手机节点", 19, t["text"], bold=True)
    txt(d, (80, 84), "小米 10 Pro · 主节点", 12.5, t["sub_text"])
    pill(img, t, 288, 64, "已连接", t["ok"], t["ok"] + (36,))
    # hero
    card(img, t, (20, 118, 370, 238))
    d = ImageDraw.Draw(img, "RGBA")
    for r, a in [(10, 30), (6.5, 60)]:
        d.ellipse([(44 - r) * S, (152 - r) * S, (44 + r) * S, (152 + r) * S], fill=t["ok"] + (a,))
    d.ellipse([40.5 * S, 148.5 * S, 47.5 * S, 155.5 * S], fill=t["ok"] + (255,))
    txt(d, (64, 140), "节点运行正常", 17, t["text"], bold=True)
    txt(d, (44, 168), "muse-phone · 加密隧道 · 延迟 38ms", 12.5, t["sub_text"])
    metrics = [("影子屏", "运行中"), ("本地 OCR", "128ms"), ("今日消耗", "12.4 积分")]
    for i, (lab, val) in enumerate(metrics):
        x = 44 + i * 112
        if i: d.line([(x - 14) * S, 196 * S, (x - 14) * S, 222 * S], fill=t["sub_text"] + (40,), width=S)
        txt(d, (x, 194), val, 15, t["text"], bold=True)
        txt(d, (x, 216), lab, 11, t["faint"])
    # quick actions
    txt(d, (24, 258), "快捷操作", 15, t["text"], bold=True)
    acts = [("chat", "私密频道"), ("spark", "许愿机"), ("layers", "影子屏"), ("bot", "智能体")]
    for i, (ic, lab) in enumerate(acts):
        x = 20 + i * 90
        card(img, t, (x, 286, x + 80, 368), radius=22)
        d = ImageDraw.Draw(img, "RGBA")
        icon(d, ic, x + 40, 316, 27, t["accent"] + (255,))
        txt(d, (x + 40, 340), lab, 12, t["text"], anchor="ma")
    # status list
    txt(d, (24, 390), "节点状态", 15, t["text"], bold=True)
    card(img, t, (20, 418, 370, 620))
    list_row(img, t, 434, "phone", "设备", "骁龙 865")
    list_row(img, t, 482, "tunnel", "加密隧道", "在线")
    list_row(img, t, 530, "shield", "指纹锁", sw=True)
    list_row(img, t, 578, "scan", "本地 OCR", "就绪", divider=False)
    # activity
    card(img, t, (20, 632, 370, 726))
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (40, 646), "最近动态", 15, t["text"], bold=True)
    txt(d, (40, 676), "游戏签到完成 · 截图已汇报", 13.5, t["sub_text"])
    txt(d, (350, 676), "09:00", 12.5, t["faint"], anchor="ra")
    txt(d, (40, 700), "许愿机已排程 · 明天 09:00", 13.5, t["sub_text"])
    txt(d, (350, 700), "23:38", 12.5, t["faint"], anchor="ra")
    bottom_nav(img, t, 0)
    return img

def bubble(base, t, x, y, maxw, text, me=False):
    d = ImageDraw.Draw(base, "RGBA")
    lines, cur = [], ""
    for ch in text:
        if d.textlength(cur + ch, font=f(15)) / S > maxw - 34:
            lines.append(cur); cur = ch
        else:
            cur += ch
    if cur: lines.append(cur)
    w = max(d.textlength(ln, font=f(15)) / S for ln in lines) + 34
    h = len(lines) * 23 + 26
    if me:
        grad_rr(base, (x + maxw - w, y, x + maxw, y + h), 22, t["accent"], t["accent2"])
        d = ImageDraw.Draw(base, "RGBA"); col = (255, 255, 255); bx = x + maxw - w
    else:
        card(base, t, (x, y, x + w, y + h), radius=22)
        d = ImageDraw.Draw(base, "RGBA"); col = t["text"]; bx = x
    for i, ln in enumerate(lines):
        txt(d, (bx + 17, y + 13 + i * 23), ln, 15, col)
    return y + h

def screen_chat(t):
    img = background(t); d = ImageDraw.Draw(img, "RGBA"); status_bar(d, t)
    card(img, t, (16, 50, 374, 122), radius=28)
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "back", 40, 86, 22, t["text"] + (255,))
    logo(img, t, 60, 63, 46, 15)
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (120, 66), "私密频道", 17, t["text"], bold=True)
    d.ellipse([120 * S, 96 * S, 128 * S, 104 * S], fill=t["ok"] + (255,))
    txt(d, (134, 92), "端到端加密 · 已连接", 12, t["sub_text"])
    icon(d, "shield", 344, 86, 24, t["accent"] + (255,))
    # date + encryption notice
    pill(img, t, 163, 138, "今天 23:36", t["sub_text"], t["chip"])
    y = bubble(img, t, 76, 176, 294, "明天早上帮我把游戏签到做了，顺便整理一下下载文件夹", me=True)
    txt(ImageDraw.Draw(img, "RGBA"), (370, y + 4), "已读", 10.5, t["faint"], anchor="ra")
    y = bubble(img, t, 20, y + 24, 300, "收到 ✓ 已排进许愿机，明天 09:00 在影子屏后台执行，不打扰你。")
    # file card
    y += 14
    card(img, t, (20, y, 292, y + 72), radius=22)
    d = fill_rr(img, (36, y + 14, 80, y + 58), 13, t["accent"] + (40,))
    icon(d, "file", 58, y + 36, 24, t["accent"] + (255,))
    txt(d, (94, y + 16), "模块清单-整理版.txt", 14.5, t["text"], bold=True)
    txt(d, (94, y + 42), "12 KB · 点击下载", 12, t["sub_text"])
    y = bubble(img, t, 238, y + 86, 132, "好，辛苦了", me=True)
    y = bubble(img, t, 20, y + 14, 262, "不客气，Boss，24 小时待命。")
    y += 16
    card(img, t, (20, y, 370, y + 64), radius=22)
    d = fill_rr(img, (36, y + 14, 72, y + 50), 12, t["accent"] + (40,))
    icon(d, "spark", 54, y + 32, 22, t["accent"] + (255,))
    txt(d, (86, y + 14), "许愿机 · 游戏签到", 14, t["text"], bold=True)
    txt(d, (86, y + 38), "明天 09:00 影子屏执行 · 约 3 积分", 12, t["sub_text"])
    pill(img, t, 292, y + 20, "已排程", t["ok"], t["ok"] + (36,))
    # input bar
    card(img, t, (16, 686, 374, 746), radius=30)
    d = ImageDraw.Draw(img, "RGBA")
    d = fill_rr(img, (28, 698, 64, 734), 18, t["chip"])
    icon(d, "plus", 46, 716, 20, t["sub_text"] + (255,))
    txt(d, (78, 716), "发消息给 Muse…", 15, t["faint"], anchor="lm")
    grad_rr(img, (318, 696, 362, 740), 22, t["accent"], t["accent2"])
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "up", 340, 718, 22, (255, 255, 255, 255), 2.2)
    bottom_nav(img, t, 1)
    return img

# ---------------------------------------------------------------- compose
def main():
    out = os.path.expanduser("~/workspace/your_files"); os.makedirs(out, exist_ok=True)
    pairs = []
    for t in THEMES:
        home, chat = screen_home(t), screen_chat(t)
        pairs.append((t, home, chat))
        # per-theme sheet: home + chat + caption
        pad, cap = 28, 92
        sheet = Image.new("RGB", (W * 2 + pad * 3, H + cap + pad), (18, 18, 24))
        sheet.paste(home.convert("RGB").resize((W, H), Image.LANCZOS), (pad, pad))
        sheet.paste(chat.convert("RGB").resize((W, H), Image.LANCZOS), (pad * 2 + W, pad))
        d = ImageDraw.Draw(sheet)
        d.text((pad, H + pad + 8), t["name"], font=ImageFont.truetype(BOLD, 30, index=2), fill=(245, 245, 250))
        d.text((pad, H + pad + 48), t["sub"] + " · 圆角 / 模糊强度 / 强调色可调",
               font=ImageFont.truetype(REG, 21, index=2), fill=(160, 165, 185))
        p = f"{out}/theme-{t['id']}.png"; sheet.save(p); print(p, sheet.size)
    # combined comparison: 5 cols (themes) x 2 rows (home/chat)
    cw, chh, pad, cap = 300, int(300 * H / W), 18, 64
    comp = Image.new("RGB", (cw * 5 + pad * 6, chh * 2 + cap + pad * 3), (14, 14, 20))
    d = ImageDraw.Draw(comp)
    for i, (t, home, chat) in enumerate(pairs):
        x = pad + i * (cw + pad)
        comp.paste(home.convert("RGB").resize((cw, chh), Image.LANCZOS), (x, pad))
        comp.paste(chat.convert("RGB").resize((cw, chh), Image.LANCZOS), (x, pad * 2 + chh))
        d.text((x + cw / 2, pad * 2 + chh * 2 + 10), t["name"],
               font=ImageFont.truetype(BOLD, 21, index=2), fill=(245, 245, 250), anchor="ma")
        d.text((x + cw / 2, pad * 2 + chh * 2 + 38), t["sub"],
               font=ImageFont.truetype(REG, 16, index=2), fill=(155, 160, 180), anchor="ma")
    p = f"{out}/theme-comparison.png"; comp.save(p); print(p, comp.size)

if __name__ == "__main__":
    main()
