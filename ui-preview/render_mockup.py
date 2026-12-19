#!/usr/bin/env python3
"""Liquid-glass UI mockup renderer (PIL) - 4 screens, accurate Chinese text."""
from PIL import Image, ImageDraw, ImageFilter, ImageFont
import math, os

S = 2  # supersample
W, H = 390*S, 844*S
FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
def f(sz, bold=False):
    return ImageFont.truetype(FONT, int(sz*S), index=0)
# TTC index 0 may be JP; SC usually index varies - text still renders

def wallpaper():
    img = Image.new("RGB", (W, H), (10, 15, 30))
    px = img.load()
    blobs = [(0.85,-0.05,0.75,(124,93,250),0.55),(-0.1,0.3,0.7,(0,180,216),0.42),
             (0.9,1.05,0.8,(255,110,160),0.34),(0.2,0.95,0.6,(60,90,250),0.35)]
    small = Image.new("RGB", (W//8, H//8))
    sp = small.load()
    for y in range(H//8):
        for x in range(W//8):
            u, v = x/(W//8), y/(H//8)
            r, g, b = 13, 18, 38
            for cx, cy, rad, col, a in blobs:
                d = math.hypot(u-cx, (v-cy)*1.6)
                wgt = max(0.0, 1-d/rad)**2 * a
                r += (col[0]-r)*wgt; g += (col[1]-g)*wgt; b += (col[2]-b)*wgt
            sp[x, y] = (int(r), int(g), int(b))
    return small.resize((W, H), Image.BILINEAR).filter(ImageFilter.GaussianBlur(30))

BASE = wallpaper().convert("RGBA")

def glass(base, box, radius=26, alpha=42):
    x0,y0,x1,y1 = [int(v*S) for v in box]
    crop = base.crop((x0,y0,x1,y1)).filter(ImageFilter.GaussianBlur(18))
    overlay = Image.new("RGBA", crop.size, (255,255,255,alpha))
    crop = Image.alpha_composite(crop.convert("RGBA"), overlay)
    mask = Image.new("L", crop.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0,0,crop.size[0]-1,crop.size[1]-1], radius*S, fill=255)
    base.paste(crop, (x0,y0), mask)
    d = ImageDraw.Draw(base)
    d.rounded_rectangle([x0,y0,x1-1,y1-1], radius*S, outline=(255,255,255,70), width=S)
    d.line([(x0+radius*S,y0+S),(x1-radius*S,y0+S)],fill=(255,255,255,110),width=S)
    return d


def blend(base, box, radius, fill, outline=None):
    x0,y0,x1,y1=[int(v*S) for v in box]
    ov=Image.new("RGBA",(x1-x0,y1-y0),(0,0,0,0))
    ImageDraw.Draw(ov).rounded_rectangle([0,0,x1-x0-1,y1-y0-1],radius*S,fill=fill,outline=outline,width=S)
    base.alpha_composite(ov,(x0,y0))
    return ImageDraw.Draw(base,"RGBA")

def txt(d, xy, s, sz, color=(242,245,255), anchor="la"):
    d.text((xy[0]*S, xy[1]*S), s, font=f(sz), fill=color, anchor=anchor)

def dot(d, cx, cy, col=(52,227,154)):
    for r,a in [(11,40),(7,80),(4.5,255)]:
        d.ellipse([(cx-r)*S,(cy-r)*S,(cx+r)*S,(cy+r)*S], fill=col+(a,) if len(col)==3 else col)

def pill(d, x, y, s, col=(93,240,178), bg=(52,227,154,46)):
    w = d.textlength(s, font=f(11.5))/S + 22
    # bg drawn by caller via blend - pill needs base; use global CURRENT
    d2 = blend(CURRENT,(x,y,x+w,y+22),11,bg,col+(160,))
    txt(d2,(x+w/2,y+11),s,11.5,col,anchor="ma"); return w

def status(d):
    txt(d,(28,20),"23:41",14); txt(d,(362,20),"5G  ▂▄▆  82%",13,anchor="ra")

def topbar(base, icon, title, sub):
    d = glass(base,(16,52,374,128),28)
    # avatar gradient block
    av = Image.new("RGBA",(46*S,46*S),(0,0,0,0))
    ad = ImageDraw.Draw(av)
    for i in range(46*S):
        t=i/(46*S); ad.line([(i,0),(i,46*S)],fill=(int(124+(0-124)*t),int(93+(180-93)*t),int(250+(216-250)*t),255))
    mask=Image.new("L",av.size,0); ImageDraw.Draw(mask).rounded_rectangle([0,0,46*S-1,46*S-1],16*S,fill=255)
    base.paste(av,(36*S,67*S),mask)
    d=ImageDraw.Draw(base)
    txt(d,(59,90),icon,20,anchor="ma")
    txt(d,(96,68),title,20)
    txt(d,(96,97),sub,12.5,(225,235,255))
    return d

def bottombar(base, active):
    d = glass(base,(20,764,370,822),30,alpha=52)
    tabs=[("⌂","首页"),("💬","频道"),("✨","许愿机"),("⚙","设置")]
    tabs=[("首","首页"),("聊","频道"),("愿","许愿机"),("设","设置")]
    for i,(ic,lab) in enumerate(tabs):
        cx=20+87.5*i+43.75
        if i==active:
            d=blend(base,(cx-34,772,cx+34,814),20,(255,255,255,40),(255,255,255,90))
        col=(255,255,255) if i==active else (200,212,240)
        txt(d,(cx,778),ic,19,col,anchor="ma"); txt(d,(cx,800),lab,11.5,col,anchor="ma")

def row(d,x,y,label,val,last=False):
    txt(d,(x,y),label,14.5); txt(d,(374-20,y),val,14,(220,232,255),anchor="ra")
    if not last: d.line([(x)*S,(y+30)*S,(354)*S,(y+30)*S],fill=(255,255,255,26),width=S)

def screen_home():
    global CURRENT
    img=BASE.copy(); CURRENT=img; d=ImageDraw.Draw(img,"RGBA"); status(d)
    topbar(img,"M","Muse 手机节点","● 已连接 · 加密隧道正常"); d=ImageDraw.Draw(img,"RGBA")
    for i,(big,lab) in enumerate([("影子屏","后台运行中 · 1 个任务"),("128ms","本地 OCR 单帧识别")]):
        x=16+i*183; glass(img,(x,142,x+175,232),26); d=ImageDraw.Draw(img,"RGBA")
        txt(d,(x+18,160),big,25); txt(d,(x+18,198),lab,12.5,(215,228,255))
    glass(img,(16,246,374,428),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,264),"节点状态",16)
    row(d,36,300,"设备","小米 10 Pro · 骁龙 865"); row(d,36,340,"隧道","muse-phone 在线")
    pass  # dot removed; row(d,36,380,"本地智能体","运行中"); row(d,36,404,"今日消耗","约 12.4 积分",True)
    glass(img,(16,442,374,596),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,460),"最近动态",16)
    row(d,36,496,"游戏签到完成","09:00"); row(d,36,536,"私密频道新消息","23:38"); row(d,36,562,"许愿机已排程","明天 09:00",True)
    # primary button
    btn=Image.new("RGBA",(342*S,54*S),(0,0,0,0)); bd=ImageDraw.Draw(btn)
    for i in range(342*S):
        t=i/(342*S); bd.line([(i,0),(i,54*S)],fill=(int(124+(90-124)*t),int(93+(139-93)*t),int(250+(250-250)*t),255))
    mask=Image.new("L",btn.size,0); ImageDraw.Draw(mask).rounded_rectangle([0,0,342*S-1,54*S-1],20*S,fill=255)
    img.paste(btn,(24*S,612*S),mask); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(195,639),"进入私密频道",16,anchor="ma")
    bottombar(img,0); return img

def bubble(img,x,y,w,text,me=False,h=None):
    d=ImageDraw.Draw(img,"RGBA")
    # wrap
    lines=[]; cur=""
    for ch in text:
        if d.textlength(cur+ch,font=f(15))/S>w-32: lines.append(cur); cur=ch
        else: cur+=ch
    if cur: lines.append(cur)
    hh=h or (len(lines)*23+24)
    if me:
        d.rounded_rectangle([x*S,y*S,(x+w)*S,(y+hh)*S],22*S,fill=(110,100,250,235))
    else:
        glass(img,(x,y,x+w,y+hh),22); d=ImageDraw.Draw(img,"RGBA")
    for i,ln in enumerate(lines): txt(d,(x+16,y+12+i*23),ln,15)
    return y+hh

def screen_chat():
    global CURRENT
    img=BASE.copy(); CURRENT=img; d=ImageDraw.Draw(img,"RGBA"); status(d)
    topbar(img,"M","私密频道","端到端加密 · 无第三方服务器"); d=ImageDraw.Draw(img,"RGBA")
    d.rounded_rectangle([155*S,142*S,235*S,166*S],12*S,fill=(0,0,0,60))
    txt(d,(195,147),"今天 23:36",11.5,(220,230,255),anchor="ma")
    y=bubble(img,96,180,278,"明天早上帮我把游戏签到做了，顺便整理一下下载文件夹",me=True)
    y=bubble(img,16,y+14,300,"收到 ✓ 已排进许愿机，明天 09:00 在影子屏后台执行，不打扰你。整理完把清单发你。")
    y+=14; glass(img,(16,y,300,y+66),22); d=ImageDraw.Draw(img,"RGBA")
    d=blend(img,(32,y+13,72,y+53),12,(255,255,255,46))
    txt(d,(52,y+33),"文",16,anchor="ma"); txt(d,(86,y+14),"模块清单-整理版.txt",14.5); txt(d,(86,y+38),"12 KB · 点击下载",12,(215,228,255))
    y=bubble(img,262,y+80,112,"好，辛苦了",me=True)
    y=bubble(img,16,y+14,252,"不客气，Boss。节点 24 小时待命。")
    glass(img,(16,690,374,748),29,alpha=52); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(38,708),"发消息给 Muse…",15,(205,218,245)); txt(d,(300,707),"＋",18,(220,232,255))
    d.ellipse([322*S,698*S,364*S,740*S],fill=(110,100,250,255)); txt(d,(343,719),"↑",18,anchor="ma")
    bottombar(img,1); return img

def wish_card(img,y,title,tags,prog=None):
    h=118 if prog else 104
    glass(img,(16,y,374,y+h),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,y+16),title,16)
    x=36
    for t in tags: x+=pill(d,x,y+52,t)+8
    if prog:
        d.rounded_rectangle([36*S,(y+90)*S,354*S,(y+96)*S],3*S,fill=(255,255,255,36))
        d.rounded_rectangle([36*S,(y+90)*S,(36+318*prog)*S,(y+96)*S],3*S,fill=(52,227,154,255))
    return y+h

def screen_wish():
    global CURRENT
    img=BASE.copy(); CURRENT=img; d=ImageDraw.Draw(img,"RGBA"); status(d)
    topbar(img,"愿","许愿机","说一句话，智能体准时干活"); d=ImageDraw.Draw(img,"RGBA")
    y=wish_card(img,142,"每天早上 9 点游戏签到，截图汇报",["下次 明天 09:00","影子屏执行","约 3 积分/次"],0.72)
    y=wish_card(img,y+14,"每晚 11 点整理下载文件夹",["下次 今晚 23:00","约 1 积分/次"],0.38)
    y=wish_card(img,y+14,"每周一检查 iKuuu 签到状态",["待首次确认","约 1 积分/次"])
    btn=Image.new("RGBA",(342*S,54*S),(0,0,0,0)); bd=ImageDraw.Draw(btn)
    for i in range(342*S):
        t=i/(342*S); bd.line([(i,0),(i,54*S)],fill=(int(124+(90-124)*t),int(93+(139-93)*t),250,255))
    mask=Image.new("L",btn.size,0); ImageDraw.Draw(mask).rounded_rectangle([0,0,342*S-1,54*S-1],20*S,fill=255)
    img.paste(btn,(24*S,(y+16)*S),mask); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(195,y+43),"＋ 许个新愿望",16,anchor="ma")
    glass(img,(24,y+82,366,y+136),20); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(195,y+109),"愿望模板",15.5,anchor="ma")
    bottombar(img,2); return img

def switch(d,x,y,on=True):
    d.rounded_rectangle([x*S,y*S,(x+50)*S,(y+29)*S],15*S,fill=(110,100,250,255) if on else (255,255,255,46))
    cx=x+35 if on else x+15
    d.ellipse([(cx-11)*S,(y+3)*S,(cx+11)*S,(y+26)*S],fill=(255,255,255,255))

def screen_settings():
    global CURRENT
    img=BASE.copy(); CURRENT=img; d=ImageDraw.Draw(img,"RGBA"); status(d)
    topbar(img,"设","设置","节点 · 智能体 · 安全"); d=ImageDraw.Draw(img,"RGBA")
    glass(img,(16,142,374,222),26); d=ImageDraw.Draw(img,"RGBA")
    d=blend(img,(36,158,84,206),16,(52,227,154,42),(52,227,154,160))
    txt(d,(60,182),"指",18,(93,240,178),anchor="ma")
    txt(d,(100,160),"指纹锁已开启",16); txt(d,(100,188),"熄屏后重新验证 · 不存生物数据",12.5,(215,228,255))
    glass(img,(16,236,374,452),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,254),"本地智能体",16)
    txt(d,(36,292),"启用智能体",14.5); switch(d,304,288)
    row(d,36,332,"模型","glm-5.3-flash ›"); row(d,36,372,"API 密钥","•••••••• 已保存")
    txt(d,(36,412),"敏感动作确认",14.5); switch(d,304,408)
    glass(img,(16,466,374,634),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,484),"外观",16)
    txt(d,(36,522),"动态取色（Monet）",14.5); switch(d,304,518)
    row(d,36,562,"背景","系统壁纸 ›"); row(d,36,598,"玻璃模糊强度","标准 ›",True)
    glass(img,(16,648,374,748),26); d=ImageDraw.Draw(img,"RGBA")
    txt(d,(36,662),"设备信任",16)
    row(d,36,692,"本机角色","主人 · 可下令"); row(d,36,718,"远程冻结","冻结全部节点 ›",True)
    bottombar(img,3); return img

screens=[("home",screen_home(),"① 首页 / 节点状态"),("chat",screen_chat(),"② 私密频道聊天"),
         ("wish",screen_wish(),"③ 许愿机"),("settings",screen_settings(),"④ 设置 / 安全")]
out=os.path.expanduser("~/workspace/your_files"); os.makedirs(out,exist_ok=True)
# composite
cw,ch=390*4+28*5,844+110
comp=Image.new("RGBA",(cw*S//2,ch*S//2),(11,14,20))
for i,(name,img,cap) in enumerate(screens):
    small=img.convert("RGB").resize((390,844),Image.LANCZOS)
    comp.paste(small,(28+i*(390+28),28))
    d=ImageDraw.Draw(comp); d.text(((28+i*(390+28)+195),892),cap,font=ImageFont.truetype(FONT,20),fill=(174,186,221),anchor="ma")
    img.convert("RGB").resize((780,1688),Image.LANCZOS).save(f"{out}/liquid-glass-{name}.png")
comp.convert("RGB").save(f"{out}/liquid-glass-preview.png")
print("done",comp.size)
