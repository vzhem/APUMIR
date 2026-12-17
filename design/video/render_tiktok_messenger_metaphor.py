#!/usr/bin/env python3
"""Render the animated APU messenger-metaphor TikTok cut.

Requires Pillow and imageio-ffmpeg. The four narration WAVs are generated separately
so each line can align with its animated scene and the final QR call-to-action.
"""
from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageOps
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
VIDEO = ROOT / "video_assets"
ASSETS = ROOT / "design" / "video" / "assets"
W, H, FPS, DURATION = 1080, 1920, 25, 25.2
FRAMES = round(FPS * DURATION)
NAVY = (8, 25, 57)
BLUE = (35, 99, 177)
GOLD = (244, 190, 77)
CREAM = (255, 246, 224)
TEAL = (102, 185, 179)
WHITE = (255, 255, 255)
INK = (19, 27, 42)
FONT_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(v):
    return max(0.0, min(1.0, v))


def ease(v):
    v = clamp(v)
    return v * v * (3.0 - 2.0 * v)


def font(size, bold=False):
    return ImageFont.truetype(BOLD_PATH if bold else FONT_PATH, size)


def centered(draw, text, y, ft, fill, cx=W // 2, stroke=0, stroke_fill=(0, 0, 0, 150)):
    b = draw.textbbox((0, 0), text, font=ft, stroke_width=stroke)
    draw.text((cx - (b[2] - b[0]) / 2 - b[0], y), text, font=ft, fill=fill,
              stroke_width=stroke, stroke_fill=stroke_fill)


def capsule(draw, text, y, ft, fill, outline=None, padx=38, pady=18):
    b = draw.textbbox((0, 0), text, font=ft)
    ww, hh = b[2] - b[0] + 2 * padx, b[3] - b[1] + 2 * pady
    x = (W - ww) // 2
    draw.rounded_rectangle((x + 5, y + 6, x + ww + 5, y + hh + 6), radius=hh // 2,
                           fill=(0, 0, 0, 90))
    draw.rounded_rectangle((x, y, x + ww, y + hh), radius=hh // 2,
                           fill=fill, outline=outline, width=3 if outline else 1)
    draw.text((x + padx, y + pady - b[1]), text, font=ft, fill=CREAM)


def make_backdrop(color=True):
    im = Image.new("RGB", (W, H), NAVY)
    d = ImageDraw.Draw(im)
    top = (13, 42, 81) if color else (60, 60, 60)
    bottom = (222, 173, 88) if color else (128, 128, 128)
    for yy in range(H):
        p = yy / (H - 1)
        col = tuple(int(top[i] * (1 - p) + bottom[i] * p) for i in range(3))
        d.line((0, yy, W, yy), fill=col)
    ground = 1495
    # A restrained geometric skyline, matching the previous APU animation series.
    buildings = [(0, 190, 710), (205, 175, 860), (390, 155, 760),
                 (800, 165, 820), (975, 150, 675)]
    for bi, (x, bw, top_y) in enumerate(buildings):
        if color:
            shade = [(23, 66, 109), (25, 77, 121), (32, 87, 127)][bi % 3]
        else:
            shade = (92 + (bi % 3) * 7,) * 3
        d.rectangle((x, top_y, x + bw, ground), fill=shade)
        for wx in range(x + 25, x + bw - 10, 42):
            for wy in range(top_y + 38, ground - 60, 58):
                if color:
                    wc = (246, 197, 98) if (wx + wy) % 3 else (92, 167, 180)
                else:
                    wc = (146, 146, 146)
                d.rounded_rectangle((wx, wy, wx + 13, wy + 20), radius=4, fill=wc)
    d.rectangle((0, ground, W, H), fill=(25, 77, 72) if color else (83, 83, 83))
    d.line((0, ground, W, ground), fill=(122, 203, 173) if color else (164, 164, 164), width=7)
    # Sidewalk rhythm creates a sense of place without clutter.
    for x in range(-120, W + 160, 220):
        d.line((x, ground + 90, x + 180, ground + 90),
               fill=(50, 117, 102) if color else (104, 104, 104), width=4)
    return im


BACKDROP_COLOR = make_backdrop(True)
BACKDROP_GRAY = ImageOps.grayscale(BACKDROP_COLOR).convert("RGB")


def draw_person(d, x, floor, shirt, skin, t, joy=0.0, wave=0.0,
                lean=0.0, scale=1.0, badge=False, facing=1):
    """Draw a deliberately simple, animated APU-series character from circles and lines."""
    s = scale
    sway = int(7 * math.sin(t * 3.3 + x * .01) * s)
    x += sway
    head_r = int(98 * s)
    head_x = int(x + lean * 18 * s)
    head_y = int(floor - 665 * s + 5 * math.sin(t * 3.7) * s)
    body_top, body_bottom = int(floor - 490 * s), int(floor - 210 * s)
    body_half = int(116 * s)
    outline = (24, 28, 38)
    legw = max(16, int(34 * s))
    hip_y = int(floor - 218 * s)
    stride = int(16 * math.sin(t * 5.0) * s)
    # Two bobbing legs and oval shoes.
    d.line((x - 40*s, hip_y, x - 68*s + stride, floor - 35*s), fill=shirt, width=legw)
    d.line((x + 42*s, hip_y, x + 66*s - stride, floor - 35*s), fill=shirt, width=legw)
    d.ellipse((x - 128*s + stride, floor - 54*s, x - 34*s + stride, floor - 3*s),
              fill=GOLD if shirt != (90, 90, 90) else (172, 172, 172), outline=outline, width=max(2, int(4*s)))
    d.ellipse((x + 33*s - stride, floor - 54*s, x + 127*s - stride, floor - 3*s),
              fill=GOLD if shirt != (90, 90, 90) else (172, 172, 172), outline=outline, width=max(2, int(4*s)))
    # Rounded body.
    d.rounded_rectangle((x - body_half, body_top, x + body_half, body_bottom),
                       radius=int(62*s), fill=shirt, outline=outline, width=max(3, int(7*s)))
    if badge:
        d.rounded_rectangle((x - 49*s, body_top + 48*s, x + 49*s, body_top + 64*s),
                           radius=int(8*s), fill=GOLD)
        d.ellipse((x + 55*s, body_top + 31*s, x + 82*s, body_top + 58*s), fill=TEAL)

    shoulder_y = int(floor - 440*s)
    # Arms are animated from low/resting to a friendly wave or a high-five.
    lift = wave * (0.5 + 0.5 * math.sin(t * 7.0))
    for side in (-1, 1):
        sx = x + side * 90*s
        if lift > 0.02 and side == facing:
            ex = x + side * (180 + 25 * math.sin(t * 5)) * s
            ey = shoulder_y - (50 + 125 * lift) * s
            hx = x + side * (220 + 32 * math.sin(t * 6)) * s
            hy = shoulder_y - (145 + 200 * lift) * s
        elif joy > .75:
            ex, ey = x + side * 165*s, shoulder_y - 115*s
            hx, hy = x + side * 215*s, shoulder_y - 245*s
        else:
            ex, ey = x + side * 145*s, shoulder_y + 55*s
            hx, hy = x + side * 150*s, shoulder_y + 130*s
        d.line((sx, shoulder_y, ex, ey, hx, hy), fill=shirt, width=max(15, int(38*s)), joint="curve")
        d.ellipse((hx - 20*s, hy - 20*s, hx + 20*s, hy + 20*s), fill=skin,
                  outline=outline, width=max(2, int(4*s)))

    # Head and very simple face.
    d.ellipse((head_x - head_r, head_y - head_r, head_x + head_r, head_y + head_r),
              fill=skin, outline=outline, width=max(3, int(7*s)))
    # A tiny curved hairline keeps each figure expressive without added complexity.
    d.arc((head_x - 84*s, head_y - 108*s, head_x + 72*s, head_y - 12*s),
          190, 345, fill=(58, 43, 42), width=max(5, int(14*s)))
    blink = int(t * 2.15 + x * .003) % 19 == 0
    eye_y = head_y - 5*s
    for side in (-1, 1):
        ex = head_x + side * 34*s
        if blink:
            d.line((ex - 8*s, eye_y, ex + 8*s, eye_y), fill=outline, width=max(2, int(5*s)))
        else:
            d.ellipse((ex - 8*s, eye_y - 10*s, ex + 8*s, eye_y + 11*s), fill=outline)
    mouth_box = (head_x - 30*s, head_y + 20*s, head_x + 30*s, head_y + 62*s)
    if joy > .55:
        d.arc(mouth_box, 10, 170, fill=(86, 43, 42), width=max(3, int(6*s)))
    else:
        d.arc(mouth_box, 195, 345, fill=(86, 43, 42), width=max(3, int(6*s)))


def draw_cart_and_gate(im, t):
    d = ImageDraw.Draw(im)
    ground = 1495
    # Shopping trolley, locked wheel, unmistakably behind a barrier.
    shift = int(45 * math.sin(t * 2.6)) if t < 1.8 else int(4 * math.sin(t * 8))
    x0 = 130 + shift
    # handle and wire basket
    d.line((x0 + 15, 1035, x0 + 103, 1035, x0 + 145, 1110), fill=(157, 157, 157), width=16)
    d.line((x0 + 135, 1110, x0 + 515, 1110, x0 + 455, 1325, x0 + 195, 1325, x0 + 135, 1110),
           fill=(165, 165, 165), width=12, joint="curve")
    d.line((x0 + 173, 1170, x0 + 495, 1170), fill=(145, 145, 145), width=8)
    for xx in (x0 + 205, x0 + 282, x0 + 359, x0 + 436):
        d.line((xx, 1118, xx - 30, 1317), fill=(143, 143, 143), width=7)
    for wx in (x0 + 205, x0 + 462):
        d.ellipse((wx - 23, ground - 63, wx + 23, ground - 17), fill=(38, 38, 38), outline=(190, 190, 190), width=7)
    # Gate bars in front of the trolley.
    for gx in range(70, 1050, 100):
        d.rounded_rectangle((gx - 8, 430, gx + 8, ground + 12), radius=8, fill=(49, 57, 67))
    d.line((55, 680, 1035, 680), fill=(53, 60, 70), width=15)
    d.line((55, 1200, 1035, 1200), fill=(53, 60, 70), width=15)
    # Heavy chain loops around one wheel and the fence; the padlock swings slightly.
    lock_y = 1370 + int(5 * math.sin(t * 8))
    chain_pts = [(x0 + 450, 1402), (x0 + 410, 1370), (x0 + 380, 1402),
                 (x0 + 355, 1370), (x0 + 325, 1402), (x0 + 300, 1370),
                 (x0 + 276, 1400)]
    d.line(chain_pts, fill=(91, 87, 80), width=19, joint="curve")
    d.rounded_rectangle((x0 + 315, lock_y - 17, x0 + 383, lock_y + 75), radius=14,
                       fill=(224, 180, 77), outline=(62, 51, 34), width=7)
    d.arc((x0 + 327, lock_y - 54, x0 + 371, lock_y + 12), 190, 350,
          fill=(222, 182, 98), width=12)
    d.ellipse((x0 + 341, lock_y + 15, x0 + 356, lock_y + 31), fill=(60, 49, 33))


def draw_max_scene(im, t):
    d = ImageDraw.Draw(im)
    # Hero turns slightly away; MAX offers a harmless, cheerful wave and gets a polite shrug.
    draw_person(d, 360, 1500, (93, 93, 93), (205, 205, 205), t, joy=.22,
                wave=.10 + .08 * math.sin(t), lean=-.8, scale=1.05, facing=-1)
    draw_person(d, 755, 1500, (124, 124, 124), (213, 213, 213), t + .6, joy=.76,
                wave=.65, lean=.2, scale=1.02, facing=1)
    d = ImageDraw.Draw(im)
    # Their hands approach and politely miss, making the social mismatch clear, not cruel.
    p = ease((t - 0.9) / 1.4)
    d.ellipse((510 - int(20*p), 1010, 550 + int(20*p), 1050), fill=(194, 194, 194))


def draw_apu_scene(t):
    im = BACKDROP_COLOR.copy()
    d = ImageDraw.Draw(im)
    floor = 1500
    # Friends step in from each side and gather around the hero.
    approach = ease((t - 7.0) / 1.3)
    left_x = int(205 + 55 * approach)
    right_x = int(880 - 65 * approach)
    hero_joy = ease((t - 8.0) / 1.0)
    draw_person(d, left_x, floor, (47, 132, 163), (255, 224, 191), t, joy=hero_joy,
                wave=.75 * hero_joy, scale=.91, badge=True, facing=1)
    draw_person(d, 535, floor, (36, 88, 159), (255, 225, 190), t + .4, joy=hero_joy,
                wave=.86 * hero_joy, scale=1.08, badge=True, facing=1)
    draw_person(d, right_x, floor, (113, 71, 153), (255, 224, 196), t + .9,
                joy=hero_joy, wave=.82 * hero_joy, scale=.96, badge=True, facing=-1)
    # A clean phone with APU and message bubbles: illustrative, not a product screenshot.
    px, py = 525, 1060
    d.rounded_rectangle((px - 72, py - 125, px + 72, py + 130), radius=25,
                       fill=(19, 26, 42), outline=GOLD, width=6)
    d.rounded_rectangle((px - 59, py - 107, px + 59, py + 112), radius=17, fill=(255, 248, 225))
    centered(d, "APU", py - 75, font(24, True), NAVY, cx=px)
    d.rounded_rectangle((px - 43, py - 27, px + 33, py + 7), radius=13, fill=(114, 190, 183))
    d.rounded_rectangle((px - 8, py + 27, px + 44, py + 61), radius=13, fill=(244, 190, 77))
    # A few cheerful, animated message bubbles float up after the greeting.
    pop = ease((t - 8.9) / .5)
    if pop:
        bob = int(10 * math.sin(t * 5))
        d.rounded_rectangle((155, 670 + bob, 392, 760 + bob), radius=33,
                           fill=(255, 248, 225), outline=GOLD, width=4)
        centered(d, "Привет!", 687 + bob, font(39, True), NAVY, cx=273)
        d.rounded_rectangle((708, 596 - bob, 1005, 691 - bob), radius=33,
                           fill=(236, 251, 248), outline=TEAL, width=4)
        centered(d, "Рады тебе!", 614 - bob, font(34, True), NAVY, cx=856)
    # Small gold and teal confetti starts only when the friends meet.
    if t > 8.4:
        for j in range(28):
            x = (j * 131 + int((t - 8.4) * (74 + j % 5 * 11))) % W
            y = (j * 173 + int((t - 8.4) * (90 + j % 4 * 13))) % 1180 + 210
            col = [GOLD, TEAL, (255, 126, 117), (157, 211, 119)][j % 4]
            if j % 2:
                d.ellipse((x, y, x + 13, y + 13), fill=col)
            else:
                d.rounded_rectangle((x, y, x + 12, y + 25), radius=5, fill=col)
    return im


def reveal_color(im, t):
    """A gold-edged color wave spreads out from the APU friend-meeting point."""
    gray = ImageOps.grayscale(im).convert("RGB")
    p = ease((t - 8.35) / 4.5)
    radius = int((W // 2 + 90) * p)
    softness = 42
    left = max(0, W // 2 - radius)
    right = min(W - 1, W // 2 + radius)
    vals = []
    for x in range(W):
        dist = abs(x - W // 2)
        vals.append(int(255 * clamp((radius + softness - dist) / softness)))
    row = Image.new("L", (W, 1))
    row.putdata(vals)
    mask = row.resize((W, H), Image.Resampling.BILINEAR)
    out = Image.composite(im, gray, mask)
    if p > .02 and p < .99:
        glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        for edge in (left, right):
            if 0 < edge < W:
                gd.line((edge, 350, edge, 1510), fill=(*GOLD, 135), width=18)
        glow = glow.filter(ImageFilter.GaussianBlur(28))
        out = Image.alpha_composite(out.convert("RGBA"), glow).convert("RGB")
        d = ImageDraw.Draw(out)
        for edge in (left, right):
            if 0 < edge < W:
                d.line((edge, 420, edge, 1470), fill=(*CREAM,), width=4)
    return out


def confetti_background(t):
    im = BACKDROP_COLOR.copy()
    d = ImageDraw.Draw(im)
    # Gentle moving gold/teal dots continue behind the final QR card.
    for j in range(44):
        x = (j * 127 + int(t * (18 + (j % 6) * 3))) % W
        y = (j * 197 + int(t * (25 + (j % 5) * 4))) % H
        col = [GOLD, TEAL, (255, 133, 119)][j % 3]
        d.ellipse((x, y, x + 10 + j % 7, y + 10 + j % 7), fill=col)
    return im


def qr_end_card(qr, t, small_title, cta_font, small_font):
    im = confetti_background(t)
    veil = Image.new("RGBA", (W, H), (6, 22, 50, 190))
    im = Image.alpha_composite(im.convert("RGBA"), veil).convert("RGB")
    d = ImageDraw.Draw(im)
    centered(d, "ПОКАЖИ ДРУГУ", 190, font(68, True), CREAM)
    centered(d, "APU", 265, font(82, True), GOLD)
    centered(d, "Сканируй QR и будь на связи", 370, small_title, TEAL)

    # Big real QR, held static and crisp for scanning/screenshotting.
    card_side = 790
    x0, y0 = (W - card_side) // 2, 465
    d.rounded_rectangle((x0, y0, x0 + card_side, y0 + card_side), radius=38,
                       fill=(255, 250, 231), outline=GOLD, width=8)
    side = 690
    code = qr.resize((side, side), Image.Resampling.NEAREST)
    im.paste(code, (W // 2 - side // 2, y0 + (card_side - side) // 2))
    d = ImageDraw.Draw(im)

    # Gentle pulsing outline encourages attention without ever covering the QR modules.
    pulse = .5 + .5 * math.sin(t * 2.4)
    d.rounded_rectangle((x0 - 10, y0 - 10, x0 + card_side + 10, y0 + card_side + 10),
                       radius=46, outline=(255, 215, 128), width=4 + int(3 * pulse))
    centered(d, "СДЕЛАЙ СКРИНШОТ  •  ПОСТАВЬ ЛАЙК", 1300, cta_font, GOLD)
    centered(d, "И ПОДЕЛИСЬ РОЛИКОМ С ДРУЗЬЯМИ", 1370, cta_font, CREAM)
    # Simple bouncing friend trio anchors the slogan, kept below TikTok's main text safe area.
    floor = 1815
    for i, x in enumerate((270, 540, 810)):
        bob = 11 * math.sin(t * 4 + i)
        shirt = ((42, 119, 160), (41, 83, 151), (114, 71, 153))[i]
        draw_person(d, x, int(floor - bob), shirt, (255, 224, 191), t + i * .3,
                    joy=1, wave=.45, scale=.43, badge=True, facing=1 if i != 2 else -1)
    return im


def main():
    qr = Image.open(ASSETS / "apk-qr.png").convert("RGB")
    f_title = font(66, True)
    f_subtitle = font(40, True)
    f_small_title = font(36, True)
    f_cta = font(37, True)
    f_qr_sub = font(38)

    audio = [
        ROOT / "design" / "video" / "apu_tiktok_telega-ru.wav",
        ROOT / "design" / "video" / "apu_tiktok_max-ru.wav",
        ROOT / "design" / "video" / "apu_tiktok_friends-ru.wav",
        ROOT / "design" / "video" / "apu_tiktok_cta-ru.wav",
    ]
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           *sum((["-i", str(p)] for p in audio), []),
           "-filter_complex",
           "[1:a]adelay=0|0,volume=0.94[a1];"
           "[2:a]adelay=4000|4000,volume=0.94[a2];"
           "[3:a]adelay=7000|7000,volume=0.94[a3];"
           "[4:a]adelay=16000|16000,volume=0.96[a4];"
           "[a1][a2][a3][a4]amix=inputs=4:duration=longest:normalize=0,"
           "alimiter=limit=0.95,apad=pad_dur=1[a]",
           "-map", "0:v:0", "-map", "[a]", "-c:v", "libx264", "-preset", "medium",
           "-crf", "18", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
           "-ar", "48000", "-movflags", "+faststart", "-t", str(DURATION),
           str(VIDEO / "APU_TikTok.mp4")]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    cover_saved = False
    qr_preview_saved = False
    try:
        for frame_no in range(FRAMES):
            t = frame_no / FPS
            if t < 4.0:
                im = BACKDROP_GRAY.copy()
                draw_cart_and_gate(im, t)
                d = ImageDraw.Draw(im)
                # Main character reaches the gate; a tug makes the chain and padlock jiggle.
                hero_x = int(785 - 28 * ease(t / 1.2))
                pull = ease((t - 1.0) / .6) * (1 - ease((t - 3.25) / .35))
                draw_person(d, hero_x, 1500, (94, 94, 94), (206, 206, 206), t,
                            joy=.02, wave=.35 * pull, lean=-.6 * pull, scale=1.0, facing=-1)
                d = ImageDraw.Draw(im)
                capsule(d, "ТЕЛЕГА", 178, font(55, True), (48, 54, 63), outline=(188, 188, 188))
                centered(d, "ЗАПЕРТА ЗА РЕШЁТКОЙ", 280, f_small_title, (242, 242, 242), stroke=2)
                centered(d, "Не достать", 1550, font(43, True), (245, 245, 245), stroke=3)
                if t < 1.7:
                    centered(d, "Тук!", 960, font(36, True), (230, 230, 230))
                if not cover_saved and t >= .55:
                    im.save(VIDEO / "APU_TikTok_cover.jpg", quality=93)
                    cover_saved = True

            elif t < 7.0:
                local = t - 4.0
                im = BACKDROP_GRAY.copy()
                draw_max_scene(im, local)
                d = ImageDraw.Draw(im)
                capsule(d, "MAX", 178, font(59, True), (76, 78, 84), outline=(194, 194, 194))
                centered(d, "ПРОСТО НЕ СОВПАЛИ", 280, f_small_title, (245, 245, 245), stroke=2)
                # A small comic pause mark above the hero as he turns away politely.
                if local > 1.1:
                    d.arc((220, 670, 288, 730), 195, 340, fill=(210, 210, 210), width=6)
                    d.arc((298, 650, 366, 710), 195, 340, fill=(210, 210, 210), width=6)

            elif t < 16.0:
                im = draw_apu_scene(t)
                im = reveal_color(im, t)
                d = ImageDraw.Draw(im)
                capsule(d, "APU", 172, font(57, True), (24, 73, 119), outline=GOLD)
                if t < 9.2:
                    centered(d, "СВОИ УЖЕ РЯДОМ", 274, f_small_title, CREAM, stroke=2)
                else:
                    # Bouncy, short copy lands as the color wave completes.
                    bob = int(6 * math.sin(t * 6))
                    centered(d, "ВСТРЕТИЛИСЬ СВОИ —", 274 + bob, f_small_title, CREAM, stroke=2)
                    centered(d, "И МИР СТАЛ ЯРКИМ!", 330 + bob, f_small_title, GOLD, stroke=2)

            else:
                im = qr_end_card(qr, t, f_qr_sub, f_cta, f_small_title)
                if not qr_preview_saved and t >= 19.0:
                    im.save(ROOT / "design" / "video" / "apu-tiktok-messenger-metaphor-qr-preview.jpg", quality=95)
                    qr_preview_saved = True

            # Fast, soft scene transitions. The animation inside every segment remains live.
            fade = 1.0
            for edge in (4.0, 7.0, 16.0):
                delta = abs(t - edge)
                if delta < .18:
                    fade = min(fade, max(.10, delta / .18))
            if fade < 1.0:
                im = Image.blend(Image.new("RGB", (W, H), NAVY), im.convert("RGB"), fade)
            proc.stdin.write(im.convert("RGB").tobytes())
        proc.stdin.close()
    except Exception:
        proc.kill()
        raise
    stderr = proc.stderr.read().decode("utf-8", "replace")
    code = proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}):\n{stderr[-5000:]}")
    if not cover_saved:
        raise SystemExit("The cover frame was not captured")
    if not qr_preview_saved:
        raise SystemExit("The final QR preview was not captured")
    print(VIDEO / "APU_TikTok.mp4")


if __name__ == "__main__":
    main()
