#!/usr/bin/env python3
"""Render two APU TikTok spots with simple, naturally moving human-like characters.

Run with: python render_tiktok_friend_campaigns.py
Requires Pillow and imageio-ffmpeg. The PASS-IT-ON concept is rendered first,
then the CHAT-REVIVAL concept, as requested by the owner.
"""
from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageOps
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "video_assets"
ASSETS = ROOT / "design" / "video" / "assets"
W, H, FPS, DURATION = 1080, 1920, 25, 25.2
FRAMES = round(FPS * DURATION)
NAVY = (7, 20, 48)
DEEP = (7, 24, 55)
BLUE = (44, 113, 191)
GOLD = (244, 190, 77)
CREAM = (255, 246, 224)
TEAL = (102, 185, 179)
WHITE = (255, 255, 255)
INK = (23, 31, 43)
FONT_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(v):
    return max(0.0, min(1.0, v))


def ease(v):
    v = clamp(v)
    return v * v * (3.0 - 2.0 * v)


def font(size, bold=False):
    return ImageFont.truetype(BOLD_PATH if bold else FONT_PATH, size)


def centered(draw, text, y, ft, fill, cx=W // 2, stroke=0, stroke_fill=(0, 0, 0, 180)):
    box = draw.textbbox((0, 0), text, font=ft, stroke_width=stroke)
    draw.text((cx - (box[2] - box[0]) / 2 - box[0], y), text, font=ft, fill=fill,
              stroke_width=stroke, stroke_fill=stroke_fill)


def capsule(draw, text, y, ft, fill, outline=GOLD, padx=40, pady=17):
    b = draw.textbbox((0, 0), text, font=ft)
    ww, hh = b[2] - b[0] + 2 * padx, b[3] - b[1] + 2 * pady
    x = (W - ww) // 2
    draw.rounded_rectangle((x + 5, y + 7, x + ww + 5, y + hh + 7), radius=hh // 2,
                           fill=(0, 0, 0, 100))
    draw.rounded_rectangle((x, y, x + ww, y + hh), radius=hh // 2,
                           fill=fill, outline=outline, width=3)
    draw.text((x + padx, y + pady - b[1]), text, font=ft, fill=CREAM)


def backdrop():
    im = Image.new("RGB", (W, H), DEEP)
    d = ImageDraw.Draw(im)
    top, bottom = (11, 35, 72), (20, 93, 102)
    for yy in range(H):
        p = yy / H
        col = tuple(int(top[i] * (1 - p) + bottom[i] * p) for i in range(3))
        d.line((0, yy, W, yy), fill=col)
    # Keep the city deliberately spare: a few soft, geometric buildings and warm windows.
    floor = 1510
    for idx, (x, bw, top_y) in enumerate([(0, 180, 760), (190, 170, 920),
                                           (785, 160, 850), (950, 160, 700)]):
        colors = [(19, 58, 97), (22, 68, 105), (26, 72, 110)]
        d.rectangle((x, top_y, x + bw, floor), fill=colors[idx % len(colors)])
        for wx in range(x + 24, x + bw - 12, 50):
            for wy in range(top_y + 50, floor - 70, 80):
                d.rounded_rectangle((wx, wy, wx + 18, wy + 25), radius=6,
                                   fill=(179, 163, 117) if (wx + wy) % 3 else (72, 141, 150))
    d.rectangle((0, floor, W, H), fill=(12, 57, 65))
    d.line((0, floor, W, floor), fill=(89, 166, 151), width=7)
    for x in range(0, W, 220):
        d.line((x, floor + 130, x + 135, floor + 130), fill=(28, 93, 92), width=5)
    return im


BACKGROUND = backdrop()


def segment(draw, a, b, color, width, outline=INK):
    """A rounded, shaded limb segment with soft joint circles."""
    ax, ay = a
    bx, by = b
    ow = max(4, int(width * .16))
    draw.line((ax, ay, bx, by), fill=outline, width=width + ow, joint="curve")
    draw.ellipse((ax - (width + ow)//2, ay - (width + ow)//2,
                  ax + (width + ow)//2, ay + (width + ow)//2), fill=outline)
    draw.ellipse((bx - (width + ow)//2, by - (width + ow)//2,
                  bx + (width + ow)//2, by + (width + ow)//2), fill=outline)
    draw.line((ax, ay, bx, by), fill=color, width=width, joint="curve")
    draw.ellipse((ax - width//2, ay - width//2, ax + width//2, ay + width//2), fill=color)
    draw.ellipse((bx - width//2, by - width//2, bx + width//2, by + width//2), fill=color)


def draw_human(draw, cx, floor, t, shirt, skin, hair, *, scale=1.0,
               action="idle", mood=0.0, facing=1, walk=0.0, arm_side=1):
    """Simplified human proportions; jointed walk, weight shifts, turns, facial expression."""
    s = scale
    phase = t * 5.4 + cx * .012
    stride = math.sin(phase) * 35 * walk * s
    weight = math.sin(phase * .5) * 7 * s
    x = cx + weight
    ground = floor - abs(math.sin(phase)) * 8 * walk * s
    pants = (39, 52, 77) if shirt != (105, 105, 105) else (83, 83, 83)
    shoe = (233, 187, 85) if shirt != (105, 105, 105) else (159, 159, 159)
    outline = (24, 30, 41)
    sw = max(18, int(42 * s))

    # Legs: hips, moving knees, ankles and oval shoes form a visible walking cycle.
    hip_y = ground - 250 * s
    hip_l = (x - 47*s, hip_y)
    hip_r = (x + 47*s, hip_y)
    knee_l = (x - 55*s + stride * .35, ground - 135*s)
    knee_r = (x + 55*s - stride * .35, ground - 135*s)
    ankle_l = (x - 58*s + stride, ground - 34*s)
    ankle_r = (x + 58*s - stride, ground - 34*s)
    segment(draw, hip_l, knee_l, pants, int(sw * .83), outline)
    segment(draw, knee_l, ankle_l, pants, int(sw * .70), outline)
    segment(draw, hip_r, knee_r, pants, int(sw * .83), outline)
    segment(draw, knee_r, ankle_r, pants, int(sw * .70), outline)
    dshoe = int(74 * s)
    draw.rounded_rectangle((ankle_l[0]-dshoe, ankle_l[1]-23*s, ankle_l[0]+8*s, ankle_l[1]+20*s),
                           radius=int(20*s), fill=shoe, outline=outline, width=max(2,int(5*s)))
    draw.rounded_rectangle((ankle_r[0]-8*s, ankle_r[1]-23*s, ankle_r[0]+dshoe, ankle_r[1]+20*s),
                           radius=int(20*s), fill=shoe, outline=outline, width=max(2,int(5*s)))

    # Torso with shoulders tapering slightly to the waist; neck visibly joins head and shirt.
    shoulder_y = ground - 470*s
    waist_y = ground - 245*s
    torso = [(x-103*s, shoulder_y+25*s), (x-77*s, shoulder_y-25*s),
             (x+77*s, shoulder_y-25*s), (x+103*s, shoulder_y+25*s),
             (x+82*s, waist_y), (x-82*s, waist_y)]
    draw.polygon(torso, fill=outline)
    inner = [(x-94*s, shoulder_y+24*s), (x-69*s, shoulder_y-12*s),
             (x+69*s, shoulder_y-12*s), (x+94*s, shoulder_y+24*s),
             (x+72*s, waist_y-7*s), (x-72*s, waist_y-7*s)]
    draw.polygon(inner, fill=shirt)
    # Simple sleeve seams and a small chest pocket add human clothing cues.
    draw.line((x-67*s, shoulder_y+45*s, x+68*s, shoulder_y+45*s),
              fill=tuple(min(255, c+28) for c in shirt), width=max(2, int(5*s)))
    draw.rounded_rectangle((x+28*s, shoulder_y+70*s, x+65*s, shoulder_y+118*s),
                           radius=int(7*s), outline=tuple(min(255,c+32) for c in shirt),
                           width=max(2,int(4*s)))
    draw.rounded_rectangle((x-25*s, shoulder_y-75*s, x+25*s, shoulder_y-20*s),
                           radius=int(12*s), fill=skin, outline=outline, width=max(2,int(4*s)))

    # Arm pose varies naturally by action. Bent elbows keep gestures human, not stick-figure.
    shoulder_l = (x-84*s, shoulder_y+17*s)
    shoulder_r = (x+84*s, shoulder_y+17*s)
    swing = math.sin(phase) * 30 * walk * s
    hands = {}
    for side, shoulder in ((-1, shoulder_l), (1, shoulder_r)):
        if action == "wave" and side == arm_side:
            elbow = (x + side*143*s, shoulder_y - 125*s + 15*s*math.sin(t*5))
            hand = (x + side*145*s, shoulder_y - 245*s + 22*s*math.sin(t*6))
        elif action == "reach" and side == arm_side:
            elbow = (x + side*128*s, shoulder_y + 37*s)
            hand = (x + side*(235 + 18*math.sin(t*4))*s, shoulder_y + 5*s)
        elif action == "celebrate":
            elbow = (x + side*135*s, shoulder_y - 92*s)
            hand = (x + side*170*s, shoulder_y - 205*s + 18*s*math.sin(t*5+side))
        elif action == "phone" and side == arm_side:
            elbow = (x + side*102*s, shoulder_y + 82*s)
            hand = (x + side*52*s, shoulder_y + 31*s)
        else:
            elbow = (x + side*(127*s + swing*.5), shoulder_y + 90*s + swing*.25)
            hand = (x + side*(140*s + swing), shoulder_y + 178*s + swing*.45)
        segment(draw, shoulder, elbow, shirt, int(37*s), outline)
        segment(draw, elbow, hand, shirt, int(31*s), outline)
        draw.ellipse((hand[0]-18*s, hand[1]-19*s, hand[0]+18*s, hand[1]+19*s),
                     fill=skin, outline=outline, width=max(2,int(4*s)))
        hands[side] = hand

    # Head and neck; eyes, a small nose and a changing mouth make the emotion readable.
    head_cx = x + facing * 9*s
    head_cy = ground - 635*s + 4*s*math.sin(t*2.8 + cx*.01)
    hw, hh = 84*s, 112*s
    draw.ellipse((head_cx-hw-4*s, head_cy-hh-4*s, head_cx+hw+4*s, head_cy+hh+4*s),
                 fill=outline)
    draw.ellipse((head_cx-hw, head_cy-hh, head_cx+hw, head_cy+hh), fill=skin)
    # Hair cap with a clean silhouette; each friend uses a distinct shade.
    draw.pieslice((head_cx-hw-2*s, head_cy-hh-10*s,
                   head_cx+hw+2*s, head_cy+2*s), 180, 360, fill=hair)
    draw.ellipse((head_cx-hw-3*s, head_cy-hh+35*s,
                  head_cx-hw+30*s, head_cy-hh+91*s), fill=hair)
    # Ear on the visible side and a small nose pointed in the direction of attention.
    ear_x = head_cx + facing*(hw-3*s)
    draw.ellipse((ear_x-14*s, head_cy-8*s, ear_x+14*s, head_cy+26*s),
                 fill=skin, outline=outline, width=max(2,int(3*s)))
    eye_y = head_cy - 8*s
    blink = int(t*1.9 + cx*.004) % 23 == 0
    gaze = facing * 5*s
    for ex in (head_cx-29*s, head_cx+27*s):
        if blink:
            draw.line((ex-7*s, eye_y, ex+7*s, eye_y), fill=outline, width=max(2,int(4*s)))
        else:
            draw.ellipse((ex-7*s+gaze, eye_y-10*s, ex+7*s+gaze, eye_y+11*s), fill=outline)
    nose_x = head_cx + facing*8*s
    draw.line((nose_x, head_cy+3*s, nose_x+facing*8*s, head_cy+21*s),
              fill=(126, 90, 81), width=max(2,int(3*s)))
    mouth = (head_cx-25*s, head_cy+32*s, head_cx+31*s, head_cy+69*s)
    if mood > .56:
        draw.arc(mouth, 4, 176, fill=(108, 52, 48), width=max(3,int(5*s)))
    elif mood < .22:
        draw.arc(mouth, 188, 352, fill=(108, 52, 48), width=max(3,int(5*s)))
    else:
        draw.line((head_cx-18*s, head_cy+53*s, head_cx+18*s, head_cy+53*s),
                  fill=(108, 52, 48), width=max(3,int(4*s)))
    return hands


def phone(draw, x, y, scale=1.0, screen_on=True):
    s = scale
    w, h = 126*s, 214*s
    draw.rounded_rectangle((x-w/2-7*s, y-h/2-7*s, x+w/2+7*s, y+h/2+7*s),
                           radius=26*s, fill=(16, 22, 36), outline=GOLD, width=max(3,int(5*s)))
    draw.rounded_rectangle((x-w/2, y-h/2, x+w/2, y+h/2), radius=21*s,
                           fill=(255, 248, 228) if screen_on else (156, 156, 156))
    if screen_on:
        d = ImageDraw.Draw(draw._image) if hasattr(draw, "_image") else draw
        # frame text is drawn separately by the caller; keep icon-like bubbles only here.
        draw.rounded_rectangle((x-40*s, y-39*s, x+27*s, y-9*s), radius=11*s, fill=TEAL)
        draw.rounded_rectangle((x-15*s, y+8*s, x+42*s, y+38*s), radius=11*s, fill=GOLD)


def bubble(draw, x, y, text, tint, t=0, ft=None, width=None):
    ft = ft or font(33, True)
    width = width or 250
    bob = int(7 * math.sin(t * 4.5))
    y += bob
    h = 74
    draw.rounded_rectangle((x-width/2+4, y+6, x+width/2+4, y+h+6), radius=28,
                           fill=(0, 0, 0, 50))
    draw.rounded_rectangle((x-width/2, y, x+width/2, y+h), radius=28,
                           fill=tint, outline=GOLD if tint[0] > 220 else TEAL, width=3)
    centered(draw, text, y+15, ft, NAVY, cx=int(x))


def draw_handoff_orbit(draw, x0, x1, y0, y1, progress, t):
    p = ease(progress)
    x = x0 + (x1-x0)*p
    y = y0 + (y1-y0)*p - math.sin(p*math.pi)*135
    # Thin, bright arc and an animated message bubble travel from one friend to another.
    draw.arc((min(x0,x1), min(y0,y1)-235, max(x0,x1), max(y0,y1)+190),
             192 if x1 > x0 else 348, 348 if x1 > x0 else 510, fill=(246, 211, 133), width=5)
    draw.ellipse((x-18, y-18, x+18, y+18), fill=CREAM, outline=GOLD, width=5)
    draw.rounded_rectangle((x+17, y-36, x+151, y+26), radius=23,
                           fill=CREAM, outline=GOLD, width=3)
    centered(draw, "Привет!", y-25, font(25, True), NAVY, cx=int(x+84))


def draw_chat_bubbles(draw, t, start=9.0):
    if t >= start:
        bubble(draw, 315, 600, "Где вы?", (255, 248, 228), t, width=260)
    if t >= start+1.15:
        bubble(draw, 790, 520, "Уже идём!", (236, 250, 247), t, width=300)


def color_reveal(im, t, start, end):
    gray = ImageOps.grayscale(im).convert("RGB")
    if t <= start:
        return gray
    if t >= end:
        return im
    p = ease((t-start)/(end-start))
    radius = int(620*p)
    softness = 46
    values = [int(255*clamp((radius+softness-abs(x-W//2))/softness)) for x in range(W)]
    row = Image.new("L", (W,1)); row.putdata(values)
    mask = row.resize((W,H), Image.Resampling.BILINEAR)
    out = Image.composite(im, gray, mask)
    if start < t < end and radius < W:
        gl = Image.new("RGBA", (W,H), (0,0,0,0)); gd = ImageDraw.Draw(gl)
        for edge in (max(0,W//2-radius), min(W-1,W//2+radius)):
            if 40 < edge < W-40:
                gd.line((edge,400,edge,1510), fill=(*GOLD,150), width=18)
        gl = gl.filter(ImageFilter.GaussianBlur(24))
        out = Image.alpha_composite(out.convert("RGBA"),gl).convert("RGB")
        od = ImageDraw.Draw(out)
        for edge in (max(0,W//2-radius), min(W-1,W//2+radius)):
            if 40 < edge < W-40:
                od.line((edge,440,edge,1480),fill=CREAM,width=4)
    return out


def confetti(draw, t, count=34):
    for i in range(count):
        x = (i*137 + int(t*(22+(i%5)*5))) % W
        y = (i*193 + int(t*(30+(i%4)*7))) % 1170 + 280
        color = (GOLD, TEAL, (250,126,118), (152,206,126))[i%4]
        if i%2:
            draw.ellipse((x,y,x+11,y+11), fill=color)
        else:
            draw.rounded_rectangle((x,y,x+11,y+25), radius=4, fill=color)


def human_group_pass(t, happy, *, first=True):
    im = BACKGROUND.copy()
    d = ImageDraw.Draw(im)
    floor = 1510
    approach = ease((t-7.0)/1.4)
    # First friend and protagonist stand naturally facing each other; later a third friend joins.
    hero_x = int(315 + 50*ease(t/2.0) + 18*math.sin(t*2.3))
    friend_x = int(770 - 35*ease((t-2.2)/2.0) - 90*approach)
    hero_walk = .82 * (1 - ease((t-2.3)/.8))
    friend_walk = .42 * ease((t-2.0)/1.2) * (1-ease((t-4.1)/.8))
    draw_human(d, hero_x, floor, t, (41,92,158), (245,209,178), (51,39,37),
               scale=1.0, action="phone" if t<6.0 else "reach", mood=.75*happy,
               facing=1, walk=hero_walk, arm_side=1)
    draw_human(d, friend_x, floor, t+.7, (42,129,154), (222,175,140), (70,48,36),
               scale=.94, action="wave" if t<8 else "reach", mood=.12+.85*happy,
               facing=-1, walk=friend_walk + .55*ease((t-6.0)/1.4), arm_side=-1)
    if t >= 9.0:
        third_x = 1000 - 210*ease((t-9.0)/2.0)
        draw_human(d, third_x, floor, t+1.3, (121,76,157), (238,196,161), (74,47,39),
                   scale=.82, action="wave" if t<12 else "celebrate", mood=.15+.82*happy,
                   facing=-1, walk=1-ease((t-11.0)/1.2), arm_side=-1)
    # Phone and APU chat are simple vector marks, not an imitation screenshot.
    phone_x, phone_y = 408, 1120
    pd = ImageDraw.Draw(im)
    phone(pd, phone_x, phone_y, .78, screen_on=True)
    centered(pd, "APU", phone_y-61, font(19,True), NAVY, cx=phone_x)
    if 4.3 < t < 7.0:
        draw_handoff_orbit(pd, 430, 720, 765, 795, (t-4.3)/2.6, t)
    if 9.1 < t < 11.7:
        draw_handoff_orbit(pd, 740, 930, 795, 725, (t-9.1)/2.5, t)
    if t >= 11.7:
        bubble(pd, 540, 610, "Вместе!", (255,248,228), t, width=230)
    if t > 8.4:
        confetti(pd,t,24)
    return im


def human_group_chat(t, happy):
    im = BACKGROUND.copy()
    d = ImageDraw.Draw(im)
    floor = 1510
    # Protagonist starts alone, then the two friends walk into the conversation.
    hero_x = 535 + int(13*math.sin(t*2.0))
    draw_human(d, hero_x, floor, t, (40,93,157), (245,211,179), (48,37,35),
               scale=1.0, action="phone" if t<5.5 else "reach", mood=.08+.86*happy,
               facing=1, walk=.18, arm_side=1)
    if t > 4.0:
        friend_l = 35 + 265*ease((t-4.0)/2.0)
        draw_human(d, friend_l, floor, t+.4, (43,132,158), (224,177,145), (80,53,41),
                   scale=.88, action="wave" if t<8 else "celebrate", mood=.12+.82*happy,
                   facing=1, walk=1-ease((t-6.0)/1.2), arm_side=1)
    if t > 7.4:
        friend_r = 1070 - 285*ease((t-7.4)/2.0)
        draw_human(d, friend_r, floor, t+1.0, (119,74,155), (238,194,158), (62,43,41),
                   scale=.9, action="wave" if t<10 else "celebrate", mood=.12+.85*happy,
                   facing=-1, walk=1-ease((t-9.0)/1.1), arm_side=-1)
    pd = ImageDraw.Draw(im)
    phone_x, phone_y = 553, 1120
    phone(pd,phone_x,phone_y,.8,screen_on=True)
    centered(pd,"APU",phone_y-63,font(20,True),NAVY,cx=phone_x)
    if 4.1 < t < 7.9:
        bubble(pd,735,620,"Привет!",(255,248,228),t,width=250)
    if t > 7.9:
        draw_chat_bubbles(pd,t,start=8.0)
    if t > 8.2:
        confetti(pd,t,30)
    return im


def final_card(qr, t, second=True):
    im = BACKGROUND.copy()
    # Navy veil gives the same premium, high-contrast APU ending as earlier TikToks.
    im = Image.alpha_composite(im.convert("RGBA"),Image.new("RGBA",(W,H),(4,17,42,215))).convert("RGB")
    d = ImageDraw.Draw(im)
    # A few tiny moving gold/teal sparks; QR itself remains motionless and crisp.
    for i in range(26):
        x=(i*147+int(t*(12+i%4*4)))%W
        y=(i*193+int(t*(16+i%5*5)))%H
        d.ellipse((x,y,x+9,y+9),fill=(GOLD,TEAL,(246,134,120))[i%3])
    centered(d,"ПОКАЖИ ДРУГУ",150,font(66,True),CREAM)
    centered(d,"APU",222,font(85,True),GOLD)
    centered(d,"Сканируй QR — и передай привет",322,font(36),TEAL)

    # Large verified QR in a cream/gold card, with an uninterrupted quiet zone.
    card=792; x0=(W-card)//2; y0=405
    d.rounded_rectangle((x0,y0,x0+card,y0+card),radius=38,fill=(255,250,232),outline=GOLD,width=8)
    side=682
    qr_resized=qr.resize((side,side),Image.Resampling.NEAREST)
    im.paste(qr_resized,(W//2-side//2,y0+(card-side)//2))
    d=ImageDraw.Draw(im)
    pulse=5+int(2*(.5+.5*math.sin(t*2.5)))
    d.rounded_rectangle((x0-11,y0-11,x0+card+11,y0+card+11),radius=47,outline=(255,216,129),width=pulse)
    centered(d,"СДЕЛАЙ СКРИНШОТ  •  ПОСТАВЬ ЛАЙК",1240,font(35,True),GOLD)
    prompt="ОТПРАВЬ РОЛИК ДРУГУ" if second else "ОТПРАВЬ ТОМУ, КТО ОЖИВЛЯЕТ ЧАТ"
    ft=font(34 if second else 30,True)
    centered(d,prompt,1306,ft,CREAM)
    # A trio of subtly bouncing friends keeps the living, colourful finale moving.
    floor=1820
    for i,x in enumerate((250,540,830)):
        bob=int(7*math.sin(t*3.6+i*.8))
        shirt=((42,129,154),(41,92,158),(121,76,157))[i]
        draw_human(d,x,floor-bob,t+i*.3,shirt,(245,212,181),(54,40,37),scale=.55,
                   action="wave",mood=1.0,facing=1 if i<2 else -1,arm_side=1 if i<2 else -1)
    return im


def timeline(second):
    if second:
        return [(0.0,4.8),(4.8,9.2),(9.2,16.0),(16.0,DURATION)]
    return [(0.0,4.0),(4.0,8.2),(8.2,16.0),(16.0,DURATION)]


def compose_audio(second, output):
    prefix="chain" if second else "chat"
    suffixes = ("hook", "reply", "together", "cta") if second else ("hook", "message", "alive", "cta")
    parts = [ROOT / "design" / "video" / f"apu-tiktok-{prefix}-{i:02d}-{suffix}.wav"
             for i, suffix in enumerate(suffixes, start=1)]
    offsets=(0,4800,9200,16000) if second else (0,4000,8200,16000)
    ffmpeg=imageio_ffmpeg.get_ffmpeg_exe()
    inputs=sum((["-i",str(p)] for p in parts),[])
    delay_filters=";".join(f"[{i+1}:a]adelay={offsets[i]}|{offsets[i]},volume=0.95[a{i}]" for i in range(4))
    mix="".join(f"[a{i}]" for i in range(4))+"amix=inputs=4:duration=longest:normalize=0,alimiter=limit=0.95,apad=pad_dur=1[a]"
    cmd=[ffmpeg,"-y","-hide_banner","-loglevel","error","-f","rawvideo","-pix_fmt","rgb24",
         "-s",f"{W}x{H}","-r",str(FPS),"-i","-",*inputs,
         "-filter_complex",delay_filters+";"+mix,"-map","0:v:0","-map","[a]",
         "-c:v","libx264","-preset","medium","-crf","18","-pix_fmt","yuv420p",
         "-c:a","aac","-b:a","160k","-ar","48000","-movflags","+faststart",
         "-t",str(DURATION),str(output)]
    return subprocess.Popen(cmd,stdin=subprocess.PIPE,stderr=subprocess.PIPE)


def render(second):
    qr=Image.open(ASSETS/"apk-qr.png").convert("RGB")
    stem="APU_TikTok_02_PassItOn" if second else "APU_TikTok_01_ChatWakeUp"
    out=OUT/f"{stem}.mp4"
    proc=compose_audio(second,out)
    segments=timeline(second)
    cover_saved=qr_saved=False
    try:
        for frame_no in range(FRAMES):
            t=frame_no/FPS
            if t<segments[0][1]:
                im=human_group_pass(t,0.0,first=True) if second else human_group_chat(t,0.0)
                d=ImageDraw.Draw(im)
                if second:
                    capsule(d,"ДАВНО НЕ ПИСАЛ?",162,font(49,True),(25,53,82,230))
                    centered(d,"Передай привет дальше",270,font(34,True),CREAM,stroke=2)
                    if t>1.8:
                        bubble(d,520,710,"Привет!",(236,236,236),t,width=252)
                else:
                    capsule(d,"КТО ОЖИВИТ ЧАТ?",162,font(49,True),(25,53,82,230))
                    centered(d,"Одно сообщение — и всё меняется",270,font(32,True),CREAM,stroke=2)
                    bubble(d,545,690,"Кто первый?",(237,237,237),t,width=300)
            elif t<segments[1][1]:
                im=human_group_pass(t,.25,first=True) if second else human_group_chat(t,.28)
                d=ImageDraw.Draw(im)
                if second:
                    capsule(d,"ОДИН ПРИВЕТ",162,font(52,True),(28,68,106,230))
                    centered(d,"уже летит к другу",270,font(35,True),CREAM,stroke=2)
                else:
                    capsule(d,"НАПИШИ ПЕРВЫМ",162,font(52,True),(28,68,106,230))
                    centered(d,"Друзья подтянутся",270,font(35,True),CREAM,stroke=2)
            elif t<segments[2][1]:
                happy=ease((t-7.0)/1.2)
                im=human_group_pass(t,happy,first=True) if second else human_group_chat(t,happy)
                d=ImageDraw.Draw(im)
                capsule(d,"APU",160,font(55,True),(25,72,122,230),outline=GOLD)
                title="ПЕРЕДАЙ ПРИВЕТ ДАЛЬШЕ" if second else "И ЧАТ УЖЕ ОЖИЛ!"
                centered(d,title,266,font(41,True),CREAM,stroke=2)
                if t>10.8:
                    centered(d,"СНОВА ВСЕ ВМЕСТЕ",329,font(33,True),GOLD,stroke=2)
            else:
                im=final_card(qr,t,second=second)
                if not qr_saved and t>=19:
                    qpath=ROOT/"design"/"video"/("apu-tiktok-pass-it-on-qr.jpg" if second else "apu-tiktok-chat-revival-qr.jpg")
                    im.save(qpath,quality=95)
                    qr_saved=True
            # Start desaturated; on the APU connection moment a color wave grows from center.
            if t < 16.0:
                im = color_reveal(im, t, 8.1, 13.4)
            # Quick, soft transitions between fully animated scenes.
            alpha=1.0
            for boundary in (segments[0][1],segments[1][1],segments[2][1]):
                delta=abs(t-boundary)
                if delta<.15:
                    alpha=min(alpha,max(.08,delta/.15))
            if alpha<1:
                im=Image.blend(Image.new("RGB",(W,H),NAVY),im.convert("RGB"),alpha)
            if not cover_saved and t>.5:
                im.save(OUT/f"{stem}_cover.jpg",quality=94)
                cover_saved=True
            proc.stdin.write(im.convert("RGB").tobytes())
        proc.stdin.close()
    except Exception:
        proc.kill()
        raise
    stderr=proc.stderr.read().decode("utf-8","replace")
    code=proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed for {stem} ({code}):\n{stderr[-4000:]}")
    if not cover_saved or not qr_saved:
        raise SystemExit(f"Expected preview frames were not captured for {stem}")
    print(out)


def main():
    OUT.mkdir(parents=True,exist_ok=True)
    # Order matters: the owner requested the second concept first, then the first.
    render(second=True)
    render(second=False)


if __name__=="__main__":
    main()
