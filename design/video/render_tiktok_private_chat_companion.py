#!/usr/bin/env python3
"""Render the APU TikTok spot: an extra, calm place for two-person chats.

This creative spot frames APU as a companion to existing messengers, not a replacement.
It shows a personal conversation without making unverified encryption or privacy guarantees.
"""
from pathlib import Path
import math
import subprocess
import sys

from PIL import Image, ImageDraw
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
VIDEO_DIR = ROOT / "design" / "video"
OUT = ROOT / "video_assets"
sys.path.insert(0, str(VIDEO_DIR))
import render_tiktok_friend_campaigns as base

W, H, FPS, DURATION = base.W, base.H, base.FPS, base.DURATION
FRAMES = round(FPS * DURATION)
NAVY, GOLD, CREAM, TEAL, WHITE = base.NAVY, base.GOLD, base.CREAM, base.TEAL, base.WHITE


def draw_notification(draw, x, y, text, t, w=330, pale=False):
    bob = int(6 * math.sin(t * 3.4 + x * .01))
    y += bob
    fill = (236, 238, 241) if pale else (247, 249, 247)
    draw.rounded_rectangle((x-w/2+4, y+7, x+w/2+4, y+77), radius=24,
                           fill=(0, 0, 0, 75))
    draw.rounded_rectangle((x-w/2, y, x+w/2, y+70), radius=24,
                           fill=fill, outline=(184, 190, 197), width=3)
    base.centered(draw, text, y+15, base.font(26, True), NAVY, cx=int(x))


def draw_people(t, happy):
    im = base.BACKGROUND.copy()
    d = ImageDraw.Draw(im)
    floor = 1510
    # A soft arch suggests a quieter conversational space; it is decorative, not a lock.
    if t >= 7.2:
        reveal = base.ease((t-7.2)/2.2)
        color = tuple(int(TEAL[i] * reveal + (92, 112, 125)[i] * (1-reveal)) for i in range(3))
        d.arc((84, 425, 996, 1615), 190, 350, fill=color, width=7)
        d.arc((110, 450, 970, 1590), 190, 350, fill=tuple(min(255,c+30) for c in color), width=3)

    # Both people have visible walking, gestures, head turns and changing expressions.
    hero_x = int(350 + 16*math.sin(t*2.1) + 34*base.ease((t-6.8)/1.4))
    base.draw_human(d, hero_x, floor, t, (41,92,158), (245,211,179), (48,37,35),
                    scale=1.0, action="phone" if t < 10.4 else "reach",
                    mood=.08+.9*happy, facing=1, walk=.16, arm_side=1)
    if t > 4.2:
        friend_progress = base.ease((t-5.2)/3.8)
        friend_x = int(935 - 150*friend_progress + 12*math.sin(t*2.0+.7))
        friend_walk = .9*(1-base.ease((t-8.4)/1.2)) + .12
        base.draw_human(d, friend_x, floor, t+.6, (42,129,154), (222,175,140), (70,48,36),
                        scale=.94, action="wave" if t < 11 else "reach",
                        mood=.12+.88*happy, facing=-1, walk=friend_walk, arm_side=-1)

    # Draw the phone after arms so the APU screen reads clearly.
    phone_x, phone_y = hero_x+58, 1118
    base.phone(d, phone_x, phone_y, .72, screen_on=True)
    base.centered(d, "APU", phone_y-57, base.font(18, True), NAVY, cx=phone_x)
    return im


def draw_scene(t):
    happy = base.ease((t-9.0)/3.6)
    im = draw_people(t, happy)
    d = ImageDraw.Draw(im)

    if t < 3.0:
        base.centered(d, "НЕ КАЖДЫЙ РАЗГОВОР", 145, base.font(42, True), CREAM, stroke=2)
        base.centered(d, "— ДЛЯ ОБЩЕГО ЧАТА", 205, base.font(40, True), TEAL, stroke=2)
        # Generic message noise around the hero—no imitation logos or real app names.
        draw_notification(d, 245, 520, "Рабочий чат · 12", t, w=310, pale=True)
        draw_notification(d, 825, 670, "Общий чат · 8", t+.3, w=300, pale=True)
        draw_notification(d, 270, 650, "Новости · 5", t+.6, w=280, pale=True)
    elif t < 9.2:
        base.capsule(d, "ЕСТЬ РАЗГОВОРЫ ТЕТ-А-ТЕТ", 145, base.font(38, True),
                     (20, 53, 86), outline=GOLD, padx=32)
        if t < 6.6:
            draw_notification(d, 760, 520, "Можно поговорить?", t, w=360)
        else:
            draw_notification(d, 740, 520, "Давай поговорим здесь", t, w=395)
        if t > 7.1:
            # Existing chat notifications settle into the background as APU becomes the focus.
            for i in range(3):
                x = 170 + i*370
                d.rounded_rectangle((x, 420, x+95, 428), radius=4, fill=(112,129,141))
    elif t < 16.8:
        base.capsule(d, "ОТДЕЛЬНОЕ МЕСТО ДЛЯ ДВОИХ", 145, base.font(36, True),
                     (20, 68, 95), outline=GOLD, padx=30)
        base.centered(d, "APU", 255, base.font(55, True), GOLD, stroke=1)
        if t < 12.2:
            draw_notification(d, 540, 490, "Давай поговорим здесь", t, w=410)
        else:
            draw_notification(d, 325, 505, "Я рядом", t, w=260)
            draw_notification(d, 740, 625, "Спасибо, что слушаешь", t+.5, w=390)
        if t > 14.1:
            base.centered(d, "СПОКОЙНО. ЛИЧНО. ВДВОЁМ.", 352,
                          base.font(31, True), GOLD, stroke=1)
    return base.color_reveal(im, t, 7.8, 12.4)


def draw_final(qr, t):
    im = base.BACKGROUND.copy()
    im = Image.alpha_composite(im.convert("RGBA"),
                               Image.new("RGBA", (W,H), (4,17,42,226))).convert("RGB")
    d = ImageDraw.Draw(im)
    base.confetti(d, t, 18)
    base.centered(d, "НЕ ВМЕСТО ПРИВЫЧНЫХ", 108, base.font(43, True), CREAM)
    base.centered(d, "А В ДОПОЛНЕНИЕ — ДЛЯ ВАС ДВОИХ", 172,
                  base.font(30, True), TEAL)
    base.centered(d, "APU", 230, base.font(78, True), GOLD)

    card, side = 750, 640
    x0, y0 = (W-card)//2, 345
    d.rounded_rectangle((x0,y0,x0+card,y0+card), radius=38,
                        fill=(255,250,232), outline=GOLD, width=8)
    im.paste(qr.resize((side,side),Image.Resampling.NEAREST),
             (W//2-side//2,y0+(card-side)//2))
    d = ImageDraw.Draw(im)
    pulse = 5 + int(2*(.5+.5*math.sin(t*2.4)))
    d.rounded_rectangle((x0-10,y0-10,x0+card+10,y0+card+10), radius=48,
                        outline=(255,220,135), width=pulse)
    base.centered(d, "УСТАНОВИ И ПОПРОБУЙ С ДРУГОМ ИЛИ ПОДРУГОЙ", 1135,
                  base.font(26, True), CREAM)
    base.centered(d, "СКРИНШОТ  •  ЛАЙК  •  ОТПРАВЬ РОЛИК", 1193,
                  base.font(29, True), GOLD)
    # The two people wave beneath the quiet, readable QR card.
    for i, x in enumerate((335, 745)):
        bob = int(5*math.sin(t*3.5+i*.9))
        base.draw_human(d, x, 1870-bob, t+i*.4,
                        ((41,92,158),(42,129,154))[i],
                        ((245,211,179),(222,175,140))[i],
                        ((48,37,35),(70,48,36))[i], scale=.54,
                        action="wave", mood=1, facing=1 if i == 0 else -1,
                        arm_side=1 if i == 0 else -1)
    return im


def start_encoder(output):
    names = ("01-hook", "02-reason", "03-chat", "04-cta")
    clips = [VIDEO_DIR / f"apu-tiktok-private-{name}.wav" for name in names]
    offsets = (0, 2600, 9800, 18000)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    inputs = sum((["-i", str(p)] for p in clips), [])
    delay = ";".join(f"[{i+1}:a]adelay={ms}|{ms},volume=0.98[a{i}]"
                      for i,ms in enumerate(offsets))
    mix = "".join(f"[a{i}]" for i in range(4)) + \
        "amix=inputs=4:duration=longest:normalize=0,alimiter=limit=0.95,apad=pad_dur=1[a]"
    cmd = [ffmpeg,"-y","-hide_banner","-loglevel","error",
           "-f","rawvideo","-pix_fmt","rgb24","-s",f"{W}x{H}","-r",str(FPS),"-i","-",
           *inputs,"-filter_complex",delay+";"+mix,"-map","0:v:0","-map","[a]",
           "-c:v","libx264","-preset","medium","-crf","18","-pix_fmt","yuv420p",
           "-c:a","aac","-b:a","160k","-ar","48000","-movflags","+faststart",
           "-t",str(DURATION),str(output)]
    return subprocess.Popen(cmd,stdin=subprocess.PIPE,stderr=subprocess.PIPE)


def render():
    OUT.mkdir(parents=True,exist_ok=True)
    qr=Image.open(ROOT/"design"/"video"/"assets"/"apk-qr.png").convert("RGB")
    output=OUT/"APU_TikTok_04_JustTwo.mp4"
    proc=start_encoder(output)
    cover_saved=qr_saved=False
    try:
        for n in range(FRAMES):
            t=n/FPS
            im=draw_final(qr,t) if t>=16.8 else draw_scene(t)
            if not qr_saved and t>=18.0:
                im.save(VIDEO_DIR/"apu-tiktok-private-chat-qr.jpg",quality=96)
                qr_saved=True
            if not cover_saved and t>=.8:
                im.save(OUT/"APU_TikTok_04_JustTwo_cover.jpg",quality=94)
                cover_saved=True
            proc.stdin.write(im.convert("RGB").tobytes())
        proc.stdin.close()
    except Exception:
        proc.kill()
        raise
    stderr=proc.stderr.read().decode("utf-8","replace")
    code=proc.wait()
    if code:
        raise RuntimeError(f"ffmpeg exited {code}: {stderr[-4000:]}")
    if not (cover_saved and qr_saved):
        raise RuntimeError("Expected cover and QR preview were not saved")
    print(output)


if __name__ == "__main__":
    render()
