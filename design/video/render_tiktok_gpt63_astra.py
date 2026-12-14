#!/usr/bin/env python3
"""Render a playful APU spot featuring a fictional GPT-6.3 Astra assistant.

Run with the existing /tmp/apu-video-env Python environment. Requires Pillow and
imageio-ffmpeg. The character is an original, friendly AI orb, not a voice or
likeness imitation of a real product.
"""
from pathlib import Path
import math
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFilter
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
VIDEO_DIR = ROOT / "design" / "video"
OUT = ROOT / "video_assets"
sys.path.insert(0, str(VIDEO_DIR))
import render_tiktok_friend_campaigns as base  # shared human animation and APU palette

W, H, FPS, DURATION = base.W, base.H, base.FPS, base.DURATION
FRAMES = round(FPS * DURATION)
NAVY, DEEP, GOLD, CREAM, TEAL, WHITE = (
    base.NAVY, base.DEEP, base.GOLD, base.CREAM, base.TEAL, base.WHITE
)


def draw_astra(draw, t):
    """A small floating assistant orb with softly pulsing rings and an expressive face."""
    x = 820 + int(13 * math.sin(t * 1.4))
    y = 505 + int(11 * math.sin(t * 2.0))
    draw.ellipse((x - 115, y - 115, x + 115, y + 115),
                 outline=(62, 144, 181), width=4)
    draw.arc((x - 130, y - 130, x + 130, y + 130),
             int(t * 50) % 360, int(t * 50) % 360 + 215,
             fill=GOLD, width=5)
    for i in range(3):
        r = 78 - i * 15
        draw.ellipse((x-r, y-r, x+r, y+r),
                     fill=(16 + i*5, 57 + i*10, 105 + i*12))
    draw.ellipse((x-60, y-57, x+60, y+60), fill=(31, 108, 151), outline=TEAL, width=4)
    # Bright, friendly eyes; curved smile subtly reacts as the chat wakes up.
    eye_y = y - 12
    draw.ellipse((x-30, eye_y-8, x-17, eye_y+8), fill=CREAM)
    draw.ellipse((x+17, eye_y-8, x+30, eye_y+8), fill=CREAM)
    smile = int(9 * math.sin(t * 2.4))
    draw.arc((x-22, y-4, x+22, y+34+smile), 12, 168, fill=CREAM, width=5)
    for i in range(6):
        ang = t * .65 + i * math.tau / 6
        sx, sy = x + int(145 * math.cos(ang)), y + int(145 * math.sin(ang))
        rad = 5 + (i % 2) * 2
        draw.ellipse((sx-rad, sy-rad, sx+rad, sy+rad), fill=(GOLD, TEAL)[i % 2])
    label = "GPT-6.3 ASTRA"
    ft = base.font(24, True)
    box = draw.textbbox((0, 0), label, font=ft)
    draw.rounded_rectangle((x-116, y+159, x+116, y+207), radius=21,
                           fill=(8, 29, 58), outline=GOLD, width=2)
    draw.text((x-(box[2]-box[0])/2, y+169), label, font=ft, fill=CREAM)


def draw_people(t, happy):
    """Human group animation without stock chat bubbles, leaving room for our dialogue."""
    im = base.BACKGROUND.copy()
    d = ImageDraw.Draw(im)
    floor = 1510
    hero_x = 535 + int(13 * math.sin(t * 2.0))
    base.draw_human(d, hero_x, floor, t, (40,93,157), (245,211,179), (48,37,35),
                    scale=1.0, action="phone" if t < 9.8 else "reach",
                    mood=.08+.86*happy, facing=1, walk=.18, arm_side=1)
    if t > 4.0:
        friend_l = 35 + 265*base.ease((t-4.0)/2.0)
        base.draw_human(d, friend_l, floor, t+.4, (43,132,158), (224,177,145),
                        (80,53,41), scale=.88,
                        action="wave" if t < 10 else "celebrate",
                        mood=.12+.82*happy, facing=1,
                        walk=1-base.ease((t-6.0)/1.2), arm_side=1)
    if t > 7.4:
        friend_r = 1070 - 285*base.ease((t-7.4)/2.0)
        base.draw_human(d, friend_r, floor, t+1.0, (119,74,155), (238,194,158),
                        (62,43,41), scale=.9,
                        action="wave" if t < 10 else "celebrate",
                        mood=.12+.85*happy, facing=-1,
                        walk=1-base.ease((t-9.0)/1.1), arm_side=-1)
    phone_x, phone_y = 553, 1120
    base.phone(d, phone_x, phone_y, .8, screen_on=True)
    base.centered(d, "APU", phone_y-63, base.font(20, True), NAVY, cx=phone_x)
    if t > 8.2:
        base.confetti(d, t, 24)
    return im


def draw_scene(t):
    # Reuse the established walking, waving, smiling human animation.
    happy = base.ease((t - 8.6) / 3.5)
    im = draw_people(t, happy)
    d = ImageDraw.Draw(im)
    draw_astra(d, t)

    if t < 4.4:
        base.capsule(d, "GPT-6.3 ASTRA", 145, base.font(48, True),
                     (20, 53, 86), outline=GOLD)
        base.centered(d, "Миллионы вариантов.", 252, base.font(36, True), CREAM, stroke=2)
        base.centered(d, "Один простой совет.", 302, base.font(34, True), TEAL, stroke=2)
        base.bubble(d, 280, 585, "Анализирую…", (238, 245, 248), t, width=290)
    elif t < 9.2:
        base.capsule(d, "СЛОЖНЫЙ ВЫБОР?", 145, base.font(48, True),
                     (20, 53, 86), outline=GOLD)
        base.centered(d, "СЕМЬ МИНУТ ВЫБИРАЕШЬ…", 255, base.font(35, True), CREAM, stroke=2)
        base.bubble(d, 280, 585, "«Привет»?", (238, 245, 248), t, width=260)
        # Ridiculously elaborate, but harmless, orbiting calculations for the joke.
        for i in range(5):
            ang = t * 1.1 + i * math.tau / 5
            x, y = 795 + 198*math.cos(ang), 640 + 198*math.sin(ang)
            d.ellipse((x-7, y-7, x+7, y+7), fill=(GOLD, TEAL)[i % 2])
    elif t < 16.7:
        base.capsule(d, "САМЫЙ УМНЫЙ ХОД", 145, base.font(46, True),
                     (18, 67, 100), outline=GOLD)
        base.centered(d, "НАПИШИ ПЕРВЫМ", 253, base.font(39, True), CREAM, stroke=2)
        if t > 10.5:
            base.bubble(d, 270, 520, "Привет!", (255, 248, 228), t, width=250)
        if t > 12.2:
            base.bubble(d, 280, 625, "Привет! Как ты?", (236, 250, 247), t, width=340)
        if t > 14.0:
            base.centered(d, "ВЕЧЕР УЖЕ СТАНОВИТСЯ ЛУЧШЕ", 334,
                          base.font(27, True), GOLD, stroke=1)
    return base.color_reveal(im, t, 8.2, 13.2)


def draw_final(qr, t):
    im = base.BACKGROUND.copy()
    veil = Image.new("RGBA", (W, H), (4, 17, 42, 226))
    im = Image.alpha_composite(im.convert("RGBA"), veil).convert("RGB")
    d = ImageDraw.Draw(im)
    # Light, moving confetti keeps the final QR card alive while preserving readability.
    base.confetti(d, t, 16)
    base.centered(d, "СОВЕТ ОТ GPT-6.3 ASTRA", 116, base.font(40, True), CREAM)
    base.centered(d, "НАПИШИ ТОМУ, КОМУ ДАВНО НЕ ПИСАЛ", 188,
                  base.font(29, True), TEAL)
    base.centered(d, "APU", 242, base.font(79, True), GOLD)
    card, side = 760, 650
    x0, y0 = (W-card)//2, 365
    d.rounded_rectangle((x0, y0, x0+card, y0+card), radius=38,
                        fill=(255, 250, 232), outline=GOLD, width=8)
    qr = qr.resize((side, side), Image.Resampling.NEAREST)
    im.paste(qr, (W//2-side//2, y0+(card-side)//2))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((x0-10, y0-10, x0+card+10, y0+card+10), radius=48,
                        outline=(255, 220, 135), width=5+int(2*(.5+.5*math.sin(t*2.4))))
    base.centered(d, "СДЕЛАЙ СКРИНШОТ  •  ПОСТАВЬ ЛАЙК", 1168,
                  base.font(31, True), GOLD)
    base.centered(d, "ОТПРАВЬ РОЛИК ДРУГУ", 1227, base.font(36, True), CREAM)
    # Three smiling friends wave below the QR; small scale keeps the code unobstructed.
    for i, x in enumerate((235, 540, 845)):
        bob = int(6 * math.sin(t*3.4+i*.8))
        base.draw_human(d, x, 1855-bob, t+i*.3,
                        ((42,129,154),(41,92,158),(121,76,157))[i],
                        (245,212,181), (54,40,37), scale=.52,
                        action="wave", mood=1.0, facing=1 if i < 2 else -1,
                        arm_side=1 if i < 2 else -1)
    return im


def audio_process(output):
    names = ["01-intro", "02-joke", "03-action", "04-cta"]
    clips = [VIDEO_DIR / f"apu-tiktok-astra-{name}.wav" for name in names]
    offsets = (0, 4800, 9700, 17600)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    inputs = sum((["-i", str(path)] for path in clips), [])
    delays = ";".join(
        f"[{i+1}:a]adelay={offsets[i]}|{offsets[i]},volume=0.98[a{i}]"
        for i in range(4)
    )
    mix = "".join(f"[a{i}]" for i in range(4)) + \
        "amix=inputs=4:duration=longest:normalize=0,alimiter=limit=0.95,apad=pad_dur=1[a]"
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}",
           "-r", str(FPS), "-i", "-", *inputs,
           "-filter_complex", delays+";"+mix, "-map", "0:v:0", "-map", "[a]",
           "-c:v", "libx264", "-preset", "medium", "-crf", "18",
           "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
           "-ar", "48000", "-movflags", "+faststart", "-t", str(DURATION), str(output)]
    return subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)


def render():
    OUT.mkdir(parents=True, exist_ok=True)
    qr = Image.open(ROOT / "design" / "video" / "assets" / "apk-qr.png").convert("RGB")
    output = OUT / "APU_TikTok_03_GPT63_Astra.mp4"
    proc = audio_process(output)
    cover_saved = qr_saved = False
    try:
        for n in range(FRAMES):
            t = n / FPS
            im = draw_final(qr, t) if t >= 16.7 else draw_scene(t)
            if t >= 16.7 and not qr_saved and t >= 18.0:
                im.save(VIDEO_DIR / "apu-tiktok-gpt63-astra-qr.jpg", quality=96)
                qr_saved = True
            if not cover_saved and t >= .8:
                im.save(OUT / "APU_TikTok_03_GPT63_Astra_cover.jpg", quality=94)
                cover_saved = True
            proc.stdin.write(im.convert("RGB").tobytes())
        proc.stdin.close()
    except Exception:
        proc.kill()
        raise
    stderr = proc.stderr.read().decode("utf-8", "replace")
    code = proc.wait()
    if code:
        raise RuntimeError(f"ffmpeg exited {code}: {stderr[-4000:]}")
    if not (cover_saved and qr_saved):
        raise RuntimeError("Expected cover/QR preview was not saved")
    print(output)


if __name__ == "__main__":
    render()
