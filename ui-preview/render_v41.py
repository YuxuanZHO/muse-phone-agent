#!/usr/bin/env python3
"""Muse Phone Agent v4.1 — chat-first Boss app previews + new app icon.
PIL precise rendering, Noto Sans CJK SC (TTC index 2), supersampled x2.
Dark liquid-glass premium style, violet->cyan gradient.
Outputs: ~/workspace/your_files/v41-{home,chat,wish,settings,preview,icon}.png
         root-frontend adaptive icon foreground/monochrome (432x432) + background xml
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

# palette
TEXT   = (244, 246, 255)
SUB    = (172, 182, 212)
FAINT  = (122, 132, 168)
VIOLET = (124, 92, 246)
VIOLET2= (168, 92, 246)
CYAN   = (0, 190, 220)
PINK   = (236, 92, 170)
OK     = (52, 227, 154)
AMBER  = (255, 184, 84)
CHIP   = (255, 255, 255, 26)

# ---------------------------------------------------------------- canvas
def background():
    sw, sh = W // 4, H // 4
    blobs = [(0.92, -0.04, 0.60, (109, 84, 246), 0.55),
             (-0.18, 0.34, 0.55, (0, 150, 199), 0.36),
             (0.98, 1.02, 0.58, (214, 84, 150), 0.24),
             (0.15, 0.92, 0.45, (64, 80, 220), 0.30)]
    top, bot = (17, 21, 42), (7, 9, 21)
    img = Image.new("RGB", (sw, sh)); px = img.load()
    for y in range(sh):
        for x in range(sw):
            u, v = x / sw, y / sh
            r, g, b = lerp(top, bot, v)
            for cx, cy, rad, col, a in blobs:
                d = math.hypot(u - cx, (v - cy) * 1.55)
                w = max(0.0, 1 - d / rad) ** 2 * a
                r += (col[0] - r) * w; g += (col[1] - g) * w; b += (col[2] - b) * w
            px[x, y] = (int(r), int(g), int(b))
    img = img.resize((W * S, H * S), Image.BILINEAR).filter(ImageFilter.GaussianBlur(6 * S))
    return img.convert("RGBA")

def card(base, box, radius=26, tint_alpha=34):
    x0, y0, x1, y1 = [int(v * S) for v in box]
    w, h = x1 - x0, y1 - y0
    crop = base.crop((x0, y0, x1, y1)).filter(ImageFilter.GaussianBlur(14 * S))
    crop = Image.alpha_composite(crop, Image.new("RGBA", (w, h), (255, 255, 255, tint_alpha)))
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w - 1, h - 1], radius * S, fill=255)
    base.paste(crop, (x0, y0), mask)
    d = ImageDraw.Draw(base, "RGBA")
    d.rounded_rectangle([x0, y0, x1 - 1, y1 - 1], radius * S, outline=(255, 255, 255, 58), width=S)
    d.line([(x0 + radius * S, y0 + S), (x1 - radius * S, y0 + S)],
           fill=(255, 255, 255, 100), width=S)
    return d

def fill_rr(base, box, radius, fill, outline=None):
    x0, y0, x1, y1 = [int(v * S) for v in box]
    ov = Image.new("RGBA", (x1 - x0, y1 - y0), (0, 0, 0, 0))
    ImageDraw.Draw(ov).rounded_rectangle([0, 0, x1 - x0 - 1, y1 - y0 - 1], radius * S,
                                         fill=fill, outline=outline, width=S)
    base.alpha_composite(ov, (x0, y0))
    return ImageDraw.Draw(base, "RGBA")

def grad_rr(base, box, radius, c1, c2, diag=True):
    x0, y0, x1, y1 = [int(v * S) for v in box]
    w, h = x1 - x0, y1 - y0
    g = Image.new("RGBA", (w, h)); px = g.load()
    for y in range(h):
        for x in range(w):
            t = (x / max(w - 1, 1) * 0.75 + y / max(h - 1, 1) * 0.25) if diag else x / max(w - 1, 1)
            px[x, y] = lerp(c1, c2, t) + (255,)
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w - 1, h - 1], radius * S, fill=255)
    base.paste(g, (x0, y0), mask)
    d = ImageDraw.Draw(base, "RGBA")
    d.line([(x0 + radius * S, y0 + S), (x1 - radius * S, y0 + S)],
           fill=(255, 255, 255, 110), width=S)
    return d

def txt(d, xy, s, sz, color, anchor="la", bold=False):
    d.text((xy[0] * S, xy[1] * S), s, font=f(sz, bold), fill=color, anchor=anchor)

def text_w(d, s, sz, bold=False):
    return d.textlength(s, font=f(sz, bold)) / S

# ---------------------------------------------------------------- icons (stroke, 24 grid)
def icon(d, kind, cx, cy, size, color, width=1.9):
    u = size / 24.0; wpx = max(1, int(width * u * S))
    def P(x, y): return ((cx + (x - 12) * u) * S, (cy + (y - 12) * u) * S)
    def line(pts, closed=False):
        pp = [P(x, y) for x, y in pts] + ([P(*pts[0])] if closed else [])
        d.line(pp, fill=color, width=wpx, joint="curve")
    def ell(box, fill=None):
        d.ellipse([P(box[0], box[1]), P(box[2], box[3])],
                  outline=color if fill is None else None, fill=fill, width=wpx)
    def rr(box, r):
        d.rounded_rectangle([P(box[0], box[1]), P(box[2], box[3])], r * u * S,
                            outline=color, width=wpx)
    if kind == "chat":
        rr((3.5, 5, 20.5, 16), 4); line([(8, 16), (8, 20.5), (13, 16)])
        for x in (8.5, 12, 15.5): ell((x - 1, 9.5, x + 1, 11.5), fill=color)
    elif kind == "spark":
        line([(12, 3), (13.8, 9.2), (20, 11), (13.8, 12.8), (12, 19),
              (10.2, 12.8), (4, 11), (10.2, 9.2)], True)
        line([(19, 16.5), (19.7, 18.8), (22, 19.5), (19.7, 20.2),
              (19, 22.5), (18.3, 20.2), (16, 19.5), (18.3, 18.8)], True)
    elif kind == "gear":
        for a in range(0, 360, 45):
            x1, y1 = 12 + 5.0 * math.cos(math.radians(a)), 12 + 5.0 * math.sin(math.radians(a))
            x2, y2 = 12 + 8.8 * math.cos(math.radians(a)), 12 + 8.8 * math.sin(math.radians(a))
            d.line([P(x1, y1), P(x2, y2)], fill=color, width=int(wpx * 1.9))
        ell((6.3, 6.3, 17.7, 17.7))
        ell((10.2, 10.2, 13.8, 13.8), fill=color)
    elif kind == "person":
        ell((8.6, 4.2, 15.4, 11))
        d.arc([P(4.5, 12.5), P(19.5, 27.5)], 180, 360, fill=color, width=wpx)
    elif kind == "shield":
        line([(12, 3.5), (19, 6), (19, 12), (12, 20.5), (5, 12), (5, 6)], True)
        line([(8.8, 12), (11.2, 14.4), (15.4, 9.8)])
    elif kind == "search":
        ell((4.5, 4.5, 16.5, 16.5)); line([(15.5, 15.5), (20.5, 20.5)])
    elif kind == "plus":
        line([(12, 5), (12, 19)]); line([(5, 12), (19, 12)])
    elif kind == "up":
        line([(12, 19), (12, 6)]); line([(6.5, 11.5), (12, 6), (17.5, 11.5)])
    elif kind == "back":
        line([(14.5, 5), (7.5, 12), (14.5, 19)])
    elif kind == "chev":
        line([(9.5, 5), (16.5, 12), (9.5, 19)])
    elif kind == "check":
        line([(5, 12.5), (10, 17.5), (19, 6.5)])
    elif kind == "bot":
        rr((5, 8.5, 19, 19), 3.5); line([(12, 8.5), (12, 5)])
        ell((10.8, 3.2, 13.2, 5.6), fill=color)
        for x in (9.5, 14.5): ell((x - 1.1, 12.4, x + 1.1, 14.6), fill=color)
        line([(9.5, 17), (14.5, 17)])
    elif kind == "file":
        line([(6, 3.5), (14, 3.5), (18.5, 8), (18.5, 20.5), (6, 20.5)], True)
        line([(14, 3.5), (14, 8), (18.5, 8)])
        line([(9, 13), (15.5, 13)]); line([(9, 16.5), (15.5, 16.5)])
    elif kind == "lock":
        rr((5.5, 10.5, 18.5, 20.5), 2.5)
        d.arc([P(8, 3.5), P(16, 13.5)], 180, 360, fill=color, width=wpx)
        ell((11, 14.2, 13, 16.2), fill=color)
    elif kind == "phone":
        rr((7, 3, 17, 21), 2.5); line([(10.5, 18), (13.5, 18)])
    elif kind == "moon":
        d.arc([P(4.5, 4), P(19.5, 20)], 60, 300, fill=color, width=wpx)
        line([(17.8, 4.6), (12.6, 12), (17.8, 19.4)])
    elif kind == "scan":
        for pts in [[(4, 8), (4, 4), (8, 4)], [(16, 4), (20, 4), (20, 8)],
                    [(20, 16), (20, 20), (16, 20)], [(8, 20), (4, 20), (4, 16)]]:
            line(pts)
        line([(7, 12), (17, 12)])
    elif kind == "layers":
        line([(12, 4), (20.5, 8.5), (12, 13), (3.5, 8.5)], True)
        line([(4.5, 12.5), (12, 16.8), (19.5, 12.5)])
        line([(4.5, 16.5), (12, 20.8), (19.5, 16.5)])
    elif kind == "clock":
        ell((4, 4, 20, 20)); line([(12, 8), (12, 12.5), (15.5, 14)])
    elif kind == "mic":
        rr((9, 3.5, 15, 14.5), 3)
        d.arc([P(6, 9), P(18, 20)], 0, 180, fill=color, width=wpx)
        line([(12, 20), (12, 22)])
    elif kind == "tunnel":
        for r in (4.5, 8):
            d.arc([P(12 - r, 12 - r), P(12 + r, 12 + r)], 200, 340, fill=color, width=wpx)
        ell((10.8, 13.8, 13.2, 16.2), fill=color)

# ---------------------------------------------------------------- pieces
def orb(base, cx, cy, r, c1, c2, letter=None, ic=None):
    """Glass gradient avatar orb with specular highlight."""
    x0, y0, x1, y1 = int((cx - r) * S), int((cy - r) * S), int((cx + r) * S), int((cy + r) * S)
    w, h = x1 - x0, y1 - y0
    g = Image.new("RGBA", (w, h)); px = g.load()
    for y in range(h):
        for x in range(w):
            t = (x / max(w - 1, 1) * 0.7 + y / max(h - 1, 1) * 0.3)
            # radial light from top-left
            dlight = math.hypot(x / w - 0.32, y / h - 0.26)
            col = lerp(c1, c2, t)
            boost = max(0.0, 1 - dlight * 1.9) ** 2 * 70
            px[x, y] = tuple(min(255, int(v + boost)) for v in col) + (255,)
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, w - 1, h - 1], fill=255)
    base.paste(g, (x0, y0), mask)
    d = ImageDraw.Draw(base, "RGBA")
    d.ellipse([x0, y0, x1 - 1, y1 - 1], outline=(255, 255, 255, 90), width=S)
    # specular streak
    hl = Image.new("RGBA", base.size, (0, 0, 0, 0))
    ImageDraw.Draw(hl).ellipse([(cx - r * 0.62) * S, (cy - r * 0.82) * S,
                                (cx + r * 0.28) * S, (cy - r * 0.34) * S],
                               fill=(255, 255, 255, 72))
    base.alpha_composite(hl.filter(ImageFilter.GaussianBlur(3 * S)))
    d = ImageDraw.Draw(base, "RGBA")
    if letter:
        txt(d, (cx, cy + r * 0.04), letter, r * 0.92, (255, 255, 255), anchor="mm", bold=True)
    if ic:
        icon(d, ic, cx, cy, r * 1.15, (255, 255, 255, 255), 2.0)
    return d

def status_bar(d):
    txt(d, (30, 21), "23:41", 14, TEXT, bold=True)
    for i, hh in enumerate([4, 6, 8, 10]):
        x = 288 + i * 5
        d.rounded_rectangle([x * S, (32 - hh) * S, (x + 3) * S, 32 * S], S, fill=TEXT + (255,))
    icon(d, "tunnel", 322, 25, 17, TEXT + (255,), 2.2)
    d.rounded_rectangle([338 * S, 21 * S, 362 * S, 33 * S], 4 * S, outline=TEXT + (160,), width=S)
    d.rounded_rectangle([340 * S, 23 * S, 356 * S, 31 * S], 2 * S, fill=TEXT + (255,))
    d.rectangle([363 * S, 24 * S, 365 * S, 30 * S], fill=TEXT + (160,))

def home_indicator(d):
    d.rounded_rectangle([160 * S, 828 * S, 230 * S, 833 * S], 3 * S, fill=(255, 255, 255, 110))

def bottom_nav(base, active):
    card(base, (20, 764, 370, 824), radius=30)
    d = ImageDraw.Draw(base, "RGBA")
    tabs = [("chat", "会话"), ("spark", "许愿机"), ("person", "我的")]
    for i, (ic, lab) in enumerate(tabs):
        cx = 20 + 116.67 * i + 58.33
        if i == active:
            d = fill_rr(base, (cx - 46, 771, cx + 46, 817), 23, (255, 255, 255, 38),
                        outline=(255, 255, 255, 46))
            col = TEXT
        else:
            col = SUB
        icon(d, ic, cx, 788, 22, col + (255,))
        txt(d, (cx, 801), lab, 11, col, anchor="ma", bold=(i == active))

def pill(base, x, y, s, fg, bg, dot=False):
    d = ImageDraw.Draw(base, "RGBA")
    w = text_w(d, s, 11.5, True) + 26 + (12 if dot else 0)
    d = fill_rr(base, (x, y, x + w, y + 26), 13, bg)
    tx = x + w / 2 + (6 if dot else 0)
    if dot:
        cx = x + 15
        d.ellipse([(cx - 6) * S, (y + 7) * S, (cx + 6) * S, (y + 19) * S], fill=fg + (52,))
        d.ellipse([(cx - 3) * S, (y + 10) * S, (cx + 3) * S, (y + 16) * S], fill=fg + (255,))
    txt(d, (tx, y + 13), s, 11.5, fg, anchor="mm", bold=True)
    return w

def gear_button(base, cx=348, cy=72):
    card(base, (cx - 22, cy - 22, cx + 22, cy + 22), radius=22)
    d = ImageDraw.Draw(base, "RGBA")
    icon(d, "gear", cx, cy, 24, TEXT + (255,))
    return d

def switch(base, x, y, on=True):
    if on:
        grad_rr(base, (x, y, x + 50, y + 30), 15, VIOLET, CYAN)
    else:
        fill_rr(base, (x, y, x + 50, y + 30), 15, CHIP)
    d = ImageDraw.Draw(base, "RGBA")
    cx = x + 35 if on else x + 15
    d.ellipse([(cx - 11) * S, (y + 4) * S, (cx + 11) * S, (y + 26) * S], fill=(255, 255, 255, 255))
    if on:
        icon(d, "check", cx, y + 15, 13, VIOLET + (255,), 2.6)

def badge(base, cx, cy, n):
    d = ImageDraw.Draw(base, "RGBA")
    d.ellipse([(cx - 10) * S, (cy - 10) * S, (cx + 10) * S, (cy + 10) * S], fill=PINK + (255,))
    txt(d, (cx, cy + 0.5), str(n), 11, (255, 255, 255), anchor="mm", bold=True)

# ---------------------------------------------------------------- home
def screen_home():
    img = background(); d = ImageDraw.Draw(img, "RGBA"); status_bar(d)
    txt(d, (22, 52), "Muse", 31, TEXT, bold=True)
    txt(d, (23, 94), "Boss，今天想让我做什么？", 13.5, SUB)
    gear_button(img)
    d = ImageDraw.Draw(img, "RGBA")
    # prominent new-session button
    grad_rr(img, (20, 128, 370, 196), 28, VIOLET, CYAN)
    d = fill_rr(img, (38, 146, 78, 186), 20, (255, 255, 255, 52),
                outline=(255, 255, 255, 80))
    icon(d, "plus", 58, 166, 24, (255, 255, 255, 255), 2.3)
    txt(d, (94, 143), "新建会话", 19, (255, 255, 255), bold=True)
    txt(d, (94, 170), "和 Muse 开始一段新对话", 12.5, (235, 240, 255))
    icon(d, "spark", 338, 166, 26, (255, 255, 255, 235), 2.0)
    # search capsule
    card(img, (20, 210, 370, 252), radius=21)
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "search", 46, 231, 20, FAINT + (255,))
    txt(d, (66, 231), "搜索会话", 14, FAINT, anchor="lm")
    # section header + status pill
    txt(d, (24, 268), "最近会话", 15, TEXT, bold=True)
    pill(img, 282, 264, "节点在线", OK, OK + (34,), dot=True)
    rows = [
        dict(c1=VIOLET, c2=CYAN, letter="M", name="Muse 私密频道",
             prev="不客气，Boss，24 小时待命。", time="23:38", unread=2, tag="加密"),
        dict(c1=VIOLET2, c2=PINK, ic="spark", name="许愿机助手",
             prev="游戏签到已排程 · 明天 09:00 执行", time="23:12", unread=0, tag=None),
        dict(c1=(0, 150, 199), c2=(52, 227, 180), ic="bot", name="本地智能体",
             prev="离线可用 · 已就绪，随时吩咐", time="昨天", unread=0, tag="本地"),
    ]
    y = 302
    for r in rows:
        card(img, (20, y, 370, y + 88), radius=26)
        orb(img, 62, y + 44, 27, r["c1"], r["c2"], letter=r.get("letter"), ic=r.get("ic"))
        d = ImageDraw.Draw(img, "RGBA")
        txt(d, (104, y + 17), r["name"], 16, TEXT, bold=True)
        if r["tag"]:
            tw = text_w(d, r["name"], 16, True)
            pill(img, 104 + tw + 10, y + 15, r["tag"], CYAN, CYAN + (34,))
            d = ImageDraw.Draw(img, "RGBA")
        txt(d, (104, y + 50), r["prev"], 13, SUB)
        txt(d, (350, y + 19), r["time"], 12, FAINT, anchor="ra")
        if r["unread"]:
            badge(img, 340, y + 60, r["unread"])
        y += 100
    # node status strip
    card(img, (20, 614, 370, 736), radius=26)
    d = ImageDraw.Draw(img, "RGBA")
    d.ellipse([38 * S, 638 * S, 50 * S, 650 * S], fill=OK + (52,))
    d.ellipse([41 * S, 641 * S, 47 * S, 647 * S], fill=OK + (255,))
    txt(d, (58, 632), "备用机节点 · muse-phone", 14.5, TEXT, bold=True)
    txt(d, (350, 633), "38ms", 13, OK, anchor="ra", bold=True)
    chips = [("layers", "影子屏运行中"), ("scan", "OCR 就绪"), ("clock", "12.4 积分")]
    x = 38
    for ic, lab in chips:
        w = text_w(d, lab, 12) + 44
        d = fill_rr(img, (x, 668, x + w, 700), 16, CHIP)
        icon(d, ic, x + 20, 684, 17, CYAN + (255,))
        txt(d, (x + 34, 684), lab, 12, SUB, anchor="lm")
        x += w + 10
    txt(d, (38, 710), "长按会话可置顶 / 免打扰", 11.5, FAINT)
    bottom_nav(img, 0)
    home_indicator(ImageDraw.Draw(img, "RGBA"))
    return img

# ---------------------------------------------------------------- chat
def bubble(base, x, y, maxw, text, me=False):
    d = ImageDraw.Draw(base, "RGBA")
    lines, cur = [], ""
    for ch in text:
        if text_w(d, cur + ch, 15) > maxw - 34:
            lines.append(cur); cur = ch
        else:
            cur += ch
    if cur: lines.append(cur)
    w = max(text_w(d, ln, 15) for ln in lines) + 34
    h = len(lines) * 23 + 26
    if me:
        grad_rr(base, (x + maxw - w, y, x + maxw, y + h), 22, VIOLET, CYAN)
        col = (255, 255, 255); bx = x + maxw - w
    else:
        card(base, (x, y, x + w, y + h), radius=22)
        col = TEXT; bx = x
    d = ImageDraw.Draw(base, "RGBA")
    for i, ln in enumerate(lines):
        txt(d, (bx + 17, y + 13 + i * 23), ln, 15, col)
    return y + h

def screen_chat():
    img = background(); d = ImageDraw.Draw(img, "RGBA"); status_bar(d)
    card(img, (16, 50, 374, 122), radius=28)
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "back", 40, 86, 22, TEXT + (255,))
    orb(img, 84, 86, 23, VIOLET, CYAN, letter="M")
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (120, 64), "Muse 私密频道", 16.5, TEXT, bold=True)
    d.ellipse([120 * S, 97 * S, 128 * S, 105 * S], fill=OK + (255,))
    txt(d, (134, 93), "端到端加密 · 节点在线", 12, SUB)
    icon(d, "shield", 344, 86, 24, CYAN + (255,))
    pill(img, 158, 136, "今天 23:36", SUB, CHIP)
    y = bubble(img, 76, 176, 294, "明天早上帮我把游戏签到做了，顺便整理一下下载文件夹", me=True)
    txt(ImageDraw.Draw(img, "RGBA"), (370, y + 5), "已读", 10.5, FAINT, anchor="ra")
    y = bubble(img, 20, y + 26, 302, "收到 ✓ 已排进许愿机，明天 09:00 在影子屏后台执行，不打扰你。")
    y += 14
    card(img, (20, y, 296, y + 72), radius=22)
    d = fill_rr(img, (36, y + 14, 80, y + 58), 13, VIOLET + (64,))
    icon(d, "file", 58, y + 36, 24, (190, 175, 255, 255))
    txt(d, (94, y + 15), "模块清单-整理版.txt", 14.5, TEXT, bold=True)
    txt(d, (94, y + 41), "12 KB · 点击下载", 12, SUB)
    y = bubble(img, 238, y + 86, 132, "好，辛苦了", me=True)
    y = bubble(img, 20, y + 14, 270, "不客气，Boss，24 小时待命。")
    y += 16
    card(img, (20, y, 370, y + 66), radius=22)
    d = fill_rr(img, (36, y + 14, 74, y + 52), 13, PINK + (56,))
    icon(d, "spark", 55, y + 33, 23, (255, 175, 215, 255))
    txt(d, (88, y + 14), "许愿机 · 游戏签到", 14, TEXT, bold=True)
    txt(d, (88, y + 39), "明天 09:00 影子屏执行 · 约 3 积分", 12, SUB)
    pill(img, 290, y + 20, "已排程", OK, OK + (34,))
    # suggestion chips
    y += 82
    x = 20
    d = ImageDraw.Draw(img, "RGBA")
    for lab in ["查节点状态", "新建许愿", "发送文件"]:
        w = text_w(d, lab, 12.5) + 32
        d = fill_rr(img, (x, y, x + w, y + 34), 17, CHIP, outline=(255, 255, 255, 40))
        txt(d, (x + w / 2, y + 17), lab, 12.5, SUB, anchor="mm")
        x += w + 10
    # typing indicator
    card(img, (20, y + 48, 118, y + 84), radius=18)
    d = ImageDraw.Draw(img, "RGBA")
    for i, a in enumerate([255, 170, 100]):
        cx = 48 + i * 22
        d.ellipse([(cx - 5) * S, (y + 61) * S, (cx + 5) * S, (y + 71) * S],
                  fill=(190, 175, 255, a))
    # capsule input
    card(img, (16, 748, 374, 812), radius=32)
    d = fill_rr(img, (28, 760, 66, 800), 19, CHIP)
    icon(d, "plus", 47, 780, 20, SUB + (255,))
    txt(d, (80, 780), "发消息给 Muse…", 15, FAINT, anchor="lm")
    icon(d, "mic", 296, 780, 22, SUB + (255,))
    grad_rr(img, (318, 758, 362, 802), 22, VIOLET, CYAN)
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "up", 340, 780, 22, (255, 255, 255, 255), 2.2)
    home_indicator(d)
    return img

# ---------------------------------------------------------------- wish
def screen_wish():
    img = background(); d = ImageDraw.Draw(img, "RGBA"); status_bar(d)
    txt(d, (22, 52), "许愿机", 31, TEXT, bold=True)
    txt(d, (23, 94), "说出愿望，我来排程执行", 13.5, SUB)
    gear_button(img)
    # hero wish composer
    card(img, (20, 128, 370, 330), radius=30)
    orb(img, 62, 172, 26, VIOLET2, PINK, ic="spark")
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (102, 150), "许个愿吧，Boss", 17, TEXT, bold=True)
    txt(d, (102, 178), "定时任务 · 后台执行 · 完成后汇报", 12.5, SUB)
    d = fill_rr(img, (38, 212, 352, 260), 24, (255, 255, 255, 20),
                outline=(255, 255, 255, 44))
    txt(d, (58, 236), "每天早上 9 点帮我游戏签到…", 14, FAINT, anchor="lm")
    icon(d, "mic", 326, 236, 20, SUB + (255,))
    grad_rr(img, (38, 272, 352, 314), 21, VIOLET, CYAN)
    d = ImageDraw.Draw(img, "RGBA")
    icon(d, "spark", 150, 293, 20, (255, 255, 255, 255), 2.0)
    txt(d, (168, 293), "许愿", 15.5, (255, 255, 255), anchor="lm", bold=True)
    # quick chips
    x, y = 20, 346
    d = ImageDraw.Draw(img, "RGBA")
    for lab in ["游戏签到", "整理文件", "定时提醒", "盯价格"]:
        w = text_w(d, lab, 12.5) + 32
        d = fill_rr(img, (x, y, x + w, y + 34), 17, CHIP, outline=(255, 255, 255, 40))
        txt(d, (x + w / 2, y + 17), lab, 12.5, SUB, anchor="mm")
        x += w + 10
    txt(d, (24, 398), "我的愿望", 15, TEXT, bold=True)
    txt(d, (366, 399), "3 个进行中", 12, FAINT, anchor="ra")
    wishes = [
        dict(ic="clock", c1=VIOLET, c2=CYAN, name="游戏签到",
             sub="每天 09:00 · 影子屏 · 约 3 积分", pill=("已排程", OK), on=True),
        dict(ic="file", c1=VIOLET2, c2=PINK, name="整理下载文件夹",
             sub="每周日 20:00 · 完成后发清单", pill=("待确认", AMBER), on=True),
        dict(ic="search", c1=(0, 150, 199), c2=(52, 227, 180), name="盯机票价格",
             sub="降价 10% 时提醒我", pill=("已暂停", FAINT), on=False),
    ]
    y = 428
    for r in wishes:
        card(img, (20, y, 370, y + 88), radius=26)
        orb(img, 62, y + 44, 25, r["c1"], r["c2"], ic=r["ic"])
        d = ImageDraw.Draw(img, "RGBA")
        txt(d, (102, y + 22), r["name"], 15.5, TEXT, bold=True)
        txt(d, (102, y + 54), r["sub"], 12.5, SUB)
        lab, col = r["pill"]
        switch(img, 304, y + 29, r["on"])
        # status pill top-right of text block
        d = ImageDraw.Draw(img, "RGBA")
        w = text_w(d, lab, 11.5, True) + 26
        pill(img, 296 - w, y + 20, lab, col, col + (34,))
        y += 100
    bottom_nav(img, 1)
    home_indicator(ImageDraw.Draw(img, "RGBA"))
    return img

# ---------------------------------------------------------------- settings
def group(base, y, title, rows):
    txt(ImageDraw.Draw(base, "RGBA"), (24, y), title, 13, FAINT, bold=True)
    top = y + 26
    h = len(rows) * 56 + 12
    card(base, (20, top, 370, top + h), radius=26)
    for i, (ic, label, val, sw) in enumerate(rows):
        ry = top + 6 + i * 56
        d = fill_rr(base, (38, ry + 10, 74, ry + 46), 12, CHIP)
        icon(d, ic, 56, ry + 28, 21, (190, 175, 255, 255))
        txt(d, (88, ry + 28), label, 15, TEXT, anchor="lm")
        if sw is not None:
            switch(base, 304, ry + 13, sw)
        elif val == "swatches":
            for j, c in enumerate([VIOLET, CYAN, PINK, OK]):
                cx = 288 + j * 22
                d.ellipse([(cx - 9) * S, (ry + 19) * S, (cx + 9) * S, (ry + 37) * S],
                          fill=c + (255,), outline=(255, 255, 255, 90), width=S)
        elif val:
            txt(d, (330, ry + 28), val, 13, SUB, anchor="rm")
            icon(d, "chev", 344, ry + 28, 16, FAINT + (255,))
        if i < len(rows) - 1:
            d = ImageDraw.Draw(base, "RGBA")
            d.line([(88 * S, (ry + 56) * S), (350 * S, (ry + 56) * S)],
                   fill=(255, 255, 255, 26), width=S)
    return top + h

def screen_settings():
    img = background(); d = ImageDraw.Draw(img, "RGBA"); status_bar(d)
    txt(d, (22, 52), "我的", 31, TEXT, bold=True)
    gear_button(img)
    # profile card
    card(img, (20, 104, 370, 196), radius=28)
    orb(img, 68, 150, 32, VIOLET, CYAN, letter="M")
    d = ImageDraw.Draw(img, "RGBA")
    txt(d, (116, 122), "Boss", 19, TEXT, bold=True)
    txt(d, (116, 152), "Muse 私密频道已绑定", 12.5, SUB)
    pill(img, 262, 136, "节点在线", OK, OK + (34,), dot=True)
    y = group(img, 216, "账号与安全", [
        ("lock", "指纹锁", None, True),
        ("shield", "私密频道", "已加密", None),
        ("phone", "备用机节点", "muse-phone", None),
    ])
    y = group(img, y + 18, "外观", [
        ("moon", "主题", "液态玻璃 · 深色", None),
        ("spark", "强调色", "swatches", None),
    ])
    y = group(img, y + 18, "智能体与积分", [
        ("bot", "本地智能体", "就绪", None),
        ("scan", "本地 OCR", "128ms", None),
    ])
    bottom_nav(img, 2)
    home_indicator(ImageDraw.Draw(img, "RGBA"))
    return img

# ---------------------------------------------------------------- icon
def make_icon(size=1024, mono=False):
    """Glass orb + M monogram. Transparent bg. Orb diameter ~62% of canvas
    (adaptive-icon safe zone friendly when scaled to 432)."""
    SS = 2
    n = size * SS
    img = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    cx = cy = n / 2
    r = n * 0.31
    if mono:
        d = ImageDraw.Draw(img)
        d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=(255, 255, 255, 255),
                  width=int(n * 0.045))
        font = ImageFont.truetype(BOLD, int(r * 1.05), index=2)
        d.text((cx, cy + r * 0.03), "M", font=font, fill=(255, 255, 255, 255), anchor="mm")
        return img.resize((size, size), Image.LANCZOS)
    # soft glow
    glow = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([cx - r * 1.12, cy - r * 1.12, cx + r * 1.12, cy + r * 1.12],
                                 fill=(124, 92, 246, 90))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(n * 0.045)))
    # orb body: diagonal violet->cyan with radial light
    orb_img = Image.new("RGBA", (n, n), (0, 0, 0, 0)); px = orb_img.load()
    x0, y0, x1, y1 = int(cx - r), int(cy - r), int(cx + r), int(cy + r)
    for y in range(y0, y1):
        for x in range(x0, x1):
            if math.hypot(x - cx, y - cy) > r:
                continue
            t = ((x - x0) / (2 * r) * 0.58 + (y - y0) / (2 * r) * 0.42)
            col = lerp((158, 88, 250), (0, 196, 230), t ** 1.35)
            dl = math.hypot(x / n - 0.36, y / n - 0.30)
            boost = max(0.0, 1 - dl * 2.1) ** 2 * 78
            # deepen bottom-right rim
            dr = math.hypot(x / n - 0.72, y / n - 0.78)
            shade = max(0.0, 1 - dr * 1.7) ** 2 * 42
            px[x, y] = tuple(max(0, min(255, int(v + boost - shade))) for v in col) + (255,)
    img.alpha_composite(orb_img)
    d = ImageDraw.Draw(img, "RGBA")
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=(255, 255, 255, 110),
              width=max(2, int(n * 0.006)))
    # specular highlight
    hl = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    ImageDraw.Draw(hl).ellipse([cx - r * 0.66, cy - r * 0.88, cx + r * 0.30, cy - r * 0.30],
                               fill=(255, 255, 255, 52))
    img.alpha_composite(hl.filter(ImageFilter.GaussianBlur(n * 0.02)))
    d = ImageDraw.Draw(img, "RGBA")
    # M monogram with soft shadow
    font = ImageFont.truetype(BOLD, int(r * 1.02), index=2)
    d.text((cx, cy + r * 0.055), "M", font=font, fill=(30, 20, 90, 60), anchor="mm")
    d.text((cx, cy + r * 0.03), "M", font=font, fill=(255, 255, 255, 255), anchor="mm")
    # spark accent top-right of orb
    sx, sy, sr = cx + r * 0.72, cy - r * 0.72, r * 0.16
    pts = [(sx, sy - sr), (sx + sr * 0.28, sy - sr * 0.28), (sx + sr, sy),
           (sx + sr * 0.28, sy + sr * 0.28), (sx, sy + sr),
           (sx - sr * 0.28, sy + sr * 0.28), (sx - sr, sy),
           (sx - sr * 0.28, sy - sr * 0.28)]
    d.polygon(pts, fill=(255, 255, 255, 235))
    return img.resize((size, size), Image.LANCZOS)

def icon_preview():
    size = 720
    img = Image.new("RGB", (size, size), (10, 13, 30))
    # deep navy gradient + blobs
    px = img.load()
    for y in range(size):
        for x in range(size):
            u, v = x / size, y / size
            r, g, b = lerp((22, 27, 56), (6, 8, 20), v)
            for cx, cy, rad, col, a in [(0.85, 0.08, 0.55, (109, 84, 246), 0.5),
                                        (0.1, 0.95, 0.5, (0, 150, 199), 0.4)]:
                dd = math.hypot(u - cx, v - cy)
                w = max(0.0, 1 - dd / rad) ** 2 * a
                r += (col[0] - r) * w; g += (col[1] - g) * w; b += (col[2] - b) * w
            px[x, y] = (int(r), int(g), int(b))
    img = img.filter(ImageFilter.GaussianBlur(4)).convert("RGBA")
    # rounded-square app tile (adaptive icon mock: navy bg + foreground)
    tile = 440; tx = ty = (size - tile) // 2 - 30
    bg = Image.new("RGBA", (tile, tile))
    bp = bg.load()
    for y in range(tile):
        for x in range(tile):
            bp[x, y] = lerp((26, 33, 70), (8, 11, 28), (x / tile * 0.4 + y / tile * 0.6)) + (255,)
    mask = Image.new("L", (tile, tile), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, tile - 1, tile - 1], 104, fill=255)
    img.paste(bg, (tx, ty), mask)
    fg = make_icon(tile)
    img.alpha_composite(fg, (tx, ty))
    d = ImageDraw.Draw(img, "RGBA")
    d.rounded_rectangle([tx, ty, tx + tile - 1, ty + tile - 1], 104,
                        outline=(255, 255, 255, 70), width=2)
    d.text((size / 2, ty + tile + 44), "Muse", font=ImageFont.truetype(BOLD, 40, index=2),
           fill=TEXT, anchor="ma")
    d.text((size / 2, ty + tile + 96), "v4.1 新图标 · 玻璃球 M 字标",
           font=ImageFont.truetype(REG, 26, index=2), fill=SUB, anchor="ma")
    return img.convert("RGB")

# ---------------------------------------------------------------- compose
def main():
    out = os.path.expanduser("~/workspace/your_files"); os.makedirs(out, exist_ok=True)
    screens = [("v41-home", screen_home(), "会话首页"),
               ("v41-chat", screen_chat(), "私密频道聊天"),
               ("v41-wish", screen_wish(), "许愿机"),
               ("v41-settings", screen_settings(), "我的 / 设置")]
    for name, img, _ in screens:
        p = f"{out}/{name}.png"; img.convert("RGB").save(p); print(p, img.size)
    # combined preview: 4 phones + captions on dark backdrop
    cw, pad, top, cap = 360, 26, 118, 64
    chh = int(cw * H / W)
    comp = Image.new("RGB", (cw * 4 + pad * 5, top + chh + cap + pad), (12, 14, 26))
    d = ImageDraw.Draw(comp)
    d.text((pad, 34), "Muse Phone Agent v4.1", font=ImageFont.truetype(BOLD, 40, index=2),
           fill=(245, 246, 255))
    d.text((pad, 84), "会话优先 · Boss 的私密频道 · 深色液态玻璃",
           font=ImageFont.truetype(REG, 24, index=2), fill=(160, 170, 200))
    for i, (name, img, cap_t) in enumerate(screens):
        x = pad + i * (cw + pad)
        thumb = img.convert("RGB").resize((cw, chh), Image.LANCZOS)
        mask = Image.new("L", (cw, chh), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, cw - 1, chh - 1], 36, fill=255)
        comp.paste(thumb, (x, top), mask)
        d.rounded_rectangle([x, top, x + cw - 1, top + chh - 1], 36,
                            outline=(255, 255, 255, 60), width=2)
        d.text((x + cw / 2, top + chh + 16), cap_t,
               font=ImageFont.truetype(BOLD, 25, index=2), fill=(240, 242, 255), anchor="ma")
    p = f"{out}/v41-preview.png"; comp.save(p); print(p, comp.size)
    # icon preview + adaptive layers (keep existing 432x432)
    p = f"{out}/v41-icon.png"; icon_preview().save(p); print(p)
    res = os.path.expanduser(
        "~/workspace/phone-agent/droidbridge/root-frontend/src/main/res")
    fg = make_icon(432); mono = make_icon(432, mono=True)
    fg.save(f"{res}/drawable-xxxhdpi/ic_launcher_foreground.png")
    mono.save(f"{res}/drawable-xxxhdpi/ic_launcher_monochrome.png")
    print("icon layers ->", res, fg.size, mono.size)
    with open(f"{res}/drawable/ic_launcher_background.xml", "w") as fh:
        fh.write('''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="0"
                android:startY="0"
                android:endX="108"
                android:endY="108"
                android:startColor="#FF1A2146"
                android:endColor="#FF080B1C" />
        </aapt:attr>
    </path>
</vector>
''')
    print("background xml updated (deep navy gradient)")

if __name__ == "__main__":
    main()
