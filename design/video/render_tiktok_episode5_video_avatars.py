#!/usr/bin/env python3
"""Render episode 5: friends' silent looping video avatars appear across APU."""
from __future__ import annotations

import math
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageOps
import imageio_ffmpeg

from render_tiktok_episode4_group_photo import (
    W, H, FPS, NAVY, GOLD, CREAM, TEAL, CORAL, WHITE, INK,
    centered, font, round_rect, ease, pop, confetti, draw_person, draw_cat,
    gradient, create_bgm,
)

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
VOICE = OUT / "apu-tiktok-episode5-video-avatars-ru.mp3"
QR_PATH = OUT / "assets" / "apk-qr.png"
VIDEO = OUT / "apu-tiktok-episode5-video-avatars-25s.mp4"
COVER = OUT / "apu-tiktok-episode5-video-avatars-cover.jpg"
QR_PREVIEW = OUT / "apu-tiktok-episode5-video-avatars-qr-preview.jpg"
DURATION = 25.0


def avatar_face(t: float, kind: str = "friend", size: int = 144) -> Image.Image:
    """Tiny looping portrait sprite; movement remains visible even in small UI cards."""
    im = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    r = size // 2
    bg = (24, 78, 132) if kind == "friend" else (25, 88, 96)
    d.ellipse((1, 1, size-2, size-2), fill=bg)
    if kind == "cat":
        s = size / 170
        draw_cat(d, r, int(r*0.82), t, 0.65*s, party=(t > 17))
    else:
        # shoulders, face, and a wave that moves on every loop
        d.ellipse((r-55, r+20, r+55, size+42), fill=(GOLD[0], GOLD[1], GOLD[2], 255))
        d.ellipse((r-47, r-58, r+47, r+39), fill=(255, 228, 197), outline=INK, width=3)
        d.arc((r-15, r-56, r+18, r-26), 190, 500, fill=GOLD, width=7)
        eye_y = r-10
        d.ellipse((r-20, eye_y-3, r-12, eye_y+7), fill=INK)
        if int(t*2.5) % 5 == 1:
            d.arc((r+9, eye_y-6, r+25, eye_y+8), 185, 352, fill=INK, width=3)
        else:
            d.ellipse((r+12, eye_y-3, r+20, eye_y+7), fill=INK)
        mouth_h = int(3 + 9 * max(0, math.sin(t*7.0)))
        d.ellipse((r-7, r+11, r+8, r+11+mouth_h), fill=(120, 51, 56))
        wave = int(9 * math.sin(t*9.2))
        d.line((r+37, r+45, r+53, r+33-wave, r+57, r+18-wave), fill=(255, 228, 197), width=7, joint="curve")
        d.ellipse((r+50, r+11-wave, r+64, r+25-wave), fill=(255, 228, 197), outline=INK, width=1)
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size-1, size-1), fill=255)
    im.putalpha(mask)
    return im


def paste_avatar(frame: Image.Image, x: int, y: int, radius: int, t: float,
                 kind: str = "friend", pulse: bool = True):
    size = radius * 2
    sprite = avatar_face(t, kind, size)
    frame.alpha_composite(sprite, (x-radius, y-radius))
    d = ImageDraw.Draw(frame)
    d.ellipse((x-radius-4, y-radius-4, x+radius+4, y+radius+4), outline=GOLD, width=3)
    if pulse:
        p = (t * 100) % 66
        rr = radius + int(p)
        alpha = int(155 * (1-p/66))
        d.arc((x-rr, y-rr, x+rr, y+rr), int(t*95)%360, int(t*95)%360+245, fill=(*GOLD, alpha), width=3)


def background(t: float) -> Image.Image:
    im = gradient().convert("RGBA")
    d = ImageDraw.Draw(im)
    # Fast drifting gold/blue speed-lines at the opening and on transitions.
    for i in range(12):
        y = (i*93 + int(t*130)) % (H+80) - 40
        x = (i*71 + int(t*175)) % W
        length = 28 + (i % 4)*14
        d.line((x, y, x-length, y+9), fill=(*GOLD, 40 + (i%3)*15), width=2)
    # small stars keep the navy/gold visual identity alive behind UI cards
    for i in range(20):
        x = (i*149 + 41) % W
        y = (i*83 + int(t*16)) % H
        rr = 2 + i % 3
        d.ellipse((x-rr, y-rr, x+rr, y+rr), fill=(*GOLD, 120))
    return im


def phone_frame(d: ImageDraw.ImageDraw, box, label: str, t: float, accent=GOLD):
    x1, y1, x2, y2 = box
    round_rect(d, box, 24, (250, 249, 243), outline=accent, width=3)
    d.rounded_rectangle((x1+2, y1+2, x2-2, y1+45), radius=20, fill=(12, 38, 75))
    d.rectangle((x1+2, y1+27, x2-2, y1+45), fill=(12, 38, 75))
    d.text((x1+18, y1+12), label, font=font(14, True), fill=CREAM)
    d.ellipse((x2-28, y1+16, x2-17, y1+27), fill=TEAL if int(t*4)%2 else GOLD)


def screen_card(frame: Image.Image, y: int, label: str, subline: str, t: float,
                entry: float, kind: str = "friend"):
    p = ease((t-entry)/0.38)
    if p <= 0:
        return
    x = int(34 + (1-p)*510)
    d = ImageDraw.Draw(frame)
    round_rect(d, (x, y, x+470, y+126), 22, (249, 248, 241, 248), outline=GOLD, width=3)
    d.ellipse((x+14, y+14, x+98, y+98), fill=(23, 77, 129), outline=GOLD, width=2)
    paste_avatar(frame, x+56, y+56, 39, t, kind, pulse=True)
    d = ImageDraw.Draw(frame)
    d.text((x+114, y+25), label, font=font(19, True), fill=NAVY)
    d.text((x+114, y+61), subline, font=font(14), fill=(67, 78, 92))
    # moving audio-off badge communicates that the video avatar is silent
    if t > 13.1:
        badge_x = x+398
        d.ellipse((badge_x-19, y+72, badge_x+19, y+110), fill=NAVY)
        d.arc((badge_x-11, y+81, badge_x+5, y+100), 270, 90, fill=CREAM, width=3)
        d.line((badge_x+8, y+82, badge_x+8, y+101), fill=CORAL, width=3)
        d.line((badge_x+4, y+81, badge_x+13, y+102), fill=CORAL, width=3)


def caption(frame: Image.Image, text: str):
    if not text:
        return
    d = ImageDraw.Draw(frame)
    f = font(17, True)
    max_w = 480
    words, lines, current = text.split(), [], ""
    for word in words:
        candidate = (current + " " + word).strip()
        if d.textbbox((0,0), candidate, font=f)[2] <= max_w:
            current = candidate
        else:
            if current: lines.append(current)
            current = word
    if current: lines.append(current)
    h = 14 + 24*len(lines)
    y = 753-h//2
    layer = Image.new("RGBA", (500,h), (5,14,32,220))
    ImageDraw.Draw(layer).rounded_rectangle((0,0,499,h-1), radius=15, outline=(*GOLD,220), width=2)
    frame.alpha_composite(layer, (20,y))
    d = ImageDraw.Draw(frame)
    for i,line in enumerate(lines):
        centered(d, line, y+7+i*24, f, CREAM)


def cue(t: float) -> str:
    cues = [
        (0.0, 2.2, "Обычный аватар? Не сегодня!"),
        (2.2, 5.5, "В АПЮ видео друга оживает в чате,"),
        (5.5, 8.3, "контактах и даже в группе — без звука."),
        (8.3, 11.4, "Он машет тебе каждый раз, когда вы рядом."),
        (11.4, 13.4, "Ой, кот тоже включил видеоаватар"),
        (13.4, 16.0, "и уже ведёт прогноз: сегодня будет много лайков!"),
        (16.0, 18.1, "Понравился кот? Поставь лайк!"),
    ]
    return next((text for start,end,text in cues if start <= t < end), "")


def make_frame(t: float, qr: Image.Image) -> Image.Image:
    frame = background(t)
    d = ImageDraw.Draw(frame)

    if t < 2.5:
        # Active immediately: the avatar enters from the side, bounces, waves and pulses.
        progress = ease(t/0.55)
        cx = int(-78 + 218*progress + 15*math.sin(t*13))
        cy = 420 + int(18*math.sin(t*12))
        scale_r = int(112 + 22*math.sin(t*10))
        paste_avatar(frame, cx+132, cy, scale_r, t*1.7, pulse=True)
        # Phone body flies in from the opposite side and reacts to the moving avatar.
        phone_x = int(315 + 160*(1-progress) + 9*math.sin(t*18))
        round_rect(d, (phone_x, 280, phone_x+173, 607), 27, (17, 32, 55), outline=GOLD, width=4)
        round_rect(d, (phone_x+10, 294, phone_x+163, 591), 18, (247, 247, 239), outline=CREAM, width=2)
        d.text((phone_x+25, 312), "APU", font=font(15, True), fill=NAVY)
        paste_avatar(frame, phone_x+86, 432, 66, t*2.2, pulse=True)
        centered(d, "ОН ПРАВДА ДВИГАЕТСЯ?!", 90, font(26, True), GOLD)
        centered(d, "это видеоаватар друга", 136, font(18, True), CREAM)
        # Impact ticks and a golden swoosh follow the avatar into the phone.
        d.arc((62, 274, 342, 554), int(t*160), int(t*160)+240, fill=(*GOLD,220), width=5)
        for i in range(4):
            x = 150 + i*31
            yy = 600 + int(6*math.sin(t*12+i))
            d.line((x, yy, x-14, yy+25), fill=TEAL, width=4)

    elif t < 6.2:
        # Portrait gets promoted from a static icon to a living video loop.
        q = ease((t-2.5)/0.75)
        phone_frame(d, (33, 190, 507, 736), "ПРОФИЛЬ ДРУГА", t)
        centered(d, "ОБЫЧНОЕ ФОТО…", 252, font(21, True), NAVY)
        radius = int(102 + 18*math.sin(t*9))
        paste_avatar(frame, 270, 473, radius, t*2.3, pulse=True)
        if t > 3.4:
            d = ImageDraw.Draw(frame)
            # Ring becomes a looping infinity path and the word VIDEO snaps into place.
            for k in range(2):
                ang = t*175 + k*180
                d.arc((142-k*7, 340-k*7, 398+k*7, 594+k*7), ang, ang+195, fill=(*GOLD,220), width=5)
            round_rect(d, (142, 613, 398, 664), 20, NAVY, outline=GOLD, width=2)
            centered(d, "ВИДЕОАВАТАР ОЖИЛ!", 627, font(17, True), CREAM)
            centered(d, "короткий ролик играет по кругу", 678, font(15), (47, 71, 92))
        # First transition briefly pushes the card forward.
        if q < .4:
            d = ImageDraw.Draw(frame)
            d.ellipse((270-150, 473-150, 270+150, 473+150), outline=(*TEAL,int(220*(1-q))), width=7)

    elif t < 15.6:
        centered(d, "ДРУГ МАШЕТ ТЕБЕ ВЕЗДЕ", 66, font(24, True), CREAM)
        centered(d, "видеоаватар встречается в приложении", 107, font(15), TEAL)
        # Cards enter one by one; the same friend appears in different APU surfaces.
        screen_card(frame, 198, "ЧАТ С ДРУГОМ", "Аватар оживает в шапке", t, 6.2)
        screen_card(frame, 354, "СПИСОК КОНТАКТОВ", "Узнай друга с первого взгляда", t, 7.4)
        screen_card(frame, 510, "УЧАСТНИКИ ГРУППЫ", "Знакомое лицо — прямо в группе", t, 8.6)
        # Avatar travels through a looping gold path, linking each location.
        d = ImageDraw.Draw(frame)
        travel = ease((t-8.5)/5.0)
        x = int(95 + 350 * (0.5 - 0.5*math.cos(travel*math.pi*3)))
        y = int(260 + 390*travel)
        d.arc((x-26, y-26, x+26, y+26), int(t*180), int(t*180)+270, fill=GOLD, width=4)
        if 13.0 < t:
            round_rect(d, (114, 684, 426, 724), 18, (5, 22, 50, 230), outline=TEAL, width=2)
            centered(d, "ТИХО. ПО КРУГУ. БЕЗ ЗВУКА.", 695, font(15, True), CREAM)
        if 14.0 < t:
            # mute glyph pulses gently to reinforce no-audio behavior
            p = .5 + .5*math.sin(t*8)
            d.ellipse((461, 687, 506, 732), fill=NAVY, outline=(*GOLD,int(160+90*p)), width=3)
            d.line((472, 702, 481, 702, 490, 694, 490, 725, 481, 717, 472, 717, 472, 702), fill=CREAM, width=3)
            d.line((494, 698, 504, 720), fill=CORAL, width=3)
            d.line((504, 698, 494, 720), fill=CORAL, width=3)

    elif t < 19.2:
        # Cat enters as if it has its own profile, then steals the forecast.
        centered(d, "ОЙ. КОТ ТОЖЕ В СЕТИ!", 80, font(24, True), GOLD)
        centered(d, "его видеоаватар тоже ожил", 124, font(17, True), CREAM)
        round_rect(d, (40, 188, 500, 773), 34, (248, 247, 240), outline=GOLD, width=4)
        d = ImageDraw.Draw(frame)
        d.rounded_rectangle((42,190,498,253), radius=30, fill=(12,38,75))
        d.rectangle((42,226,498,253), fill=(12,38,75))
        d.text((69, 208), "ПРОФИЛЬ: КОТ", font=font(18, True), fill=CREAM)
        p = pop((t-15.6)/0.75)
        r = max(20, int(122 * min(1.0,p)))
        paste_avatar(frame, 270, 462, r, t*2.5, kind="cat", pulse=True)
        d = ImageDraw.Draw(frame)
        if t > 17.2:
            # A tiny weather chart turns the feature demo into a playful gag.
            round_rect(d, (89, 632, 451, 704), 22, (8,27,57), outline=TEAL, width=3)
            centered(d, "ПРОГНОЗ КОТА: 100% МЯУ", 653, font(17, True), CREAM)
            d.ellipse((127, 714, 159, 746), fill=GOLD)
            d.arc((181, 709, 237, 758), 185, 355, fill=TEAL, width=5)
            d.line((204, 735, 204, 759), fill=TEAL, width=4)
            d.line((195, 751, 213, 751), fill=TEAL, width=4)
            centered(d, "и много лайков!", 718, font(16, True), NAVY)

    else:
        # Final pause is playful and leaves a large, verified APK QR on screen.
        overlay = Image.new("RGBA", (W,H), (4,14,35,100))
        frame.alpha_composite(overlay)
        d = ImageDraw.Draw(frame)
        confetti(d, t-19.2, 57)
        # Side dancers and the cat remain animated behind the high-contrast QR card.
        draw_person(d, 66, 862, TEAL, GOLD, t, 0.8, dancing=True, party_hat=True)
        draw_person(d, 474, 862, CORAL, GOLD, t, 2.6, dancing=True, party_hat=True, wink=True)
        draw_cat(d, 270, 674 + int(12*math.sin(t*11)), t, 0.76, party=True)
        centered(d, "ВИДЕОАВАТАРЫ В APU", 61, font(25, True), CREAM)
        centered(d, "друг всегда рядом — даже в мини-ролике", 101, font(14, True), GOLD)
        card = Image.new("RGBA", (236,236), (255,252,241,255))
        cd = ImageDraw.Draw(card)
        cd.rounded_rectangle((0,0,235,235), radius=20, outline=GOLD, width=5)
        qr_img = qr.resize((202,202), Image.Resampling.NEAREST)
        card.alpha_composite(qr_img.convert("RGBA"), (17,17))
        bob = int(4*math.sin(t*4.5))
        frame.alpha_composite(card, (152, 201+bob))
        d = ImageDraw.Draw(frame)
        centered(d, "СКАНИРУЙ QR — СКАЧАЙ APU", 455, font(13, True), CREAM)
        centered(d, "ПОНРАВИЛСЯ КОТ? ПОСТАВЬ ЛАЙК!", 504, font(16, True), GOLD)
        centered(d, "apu.clan.su/downloads/app-release.apk", 531, font(9), TEAL)
        # Cat's forecast stamp bounces into the final corner.
        d.ellipse((410, 580, 520, 690), fill=NAVY, outline=GOLD, width=3)
        centered(d, "100%", 608, font(20, True), CREAM, cx=465)
        centered(d, "МЯУ", 638, font(17, True), GOLD, cx=465)
        if not hasattr(make_frame, "preview_saved"):
            frame.convert("RGB").save(QR_PREVIEW, quality=94)
            make_frame.preview_saved = True

    text = cue(t)
    if text and t < 18.4:
        caption(frame, text)
    return frame.convert("RGB")


def main():
    if not VOICE.exists() or not QR_PATH.exists():
        raise SystemExit("Missing episode voice or APK QR asset")
    qr = Image.open(QR_PATH).convert("RGB")
    bgm = Path("/tmp/apu-tiktok-episode5-bgm.wav")
    create_bgm(bgm)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    audio_filter = "[1:a]volume=1.0[voice];[2:a]volume=0.45[bg];[voice][bg]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0,alimiter=limit=0.95[a]"
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-i", str(VOICE), "-i", str(bgm), "-filter_complex", audio_filter,
           "-map", "0:v", "-map", "[a]", "-vf", "scale=1080:1920:flags=lanczos",
           "-c:v", "libx264", "-preset", "fast", "-crf", "19", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-movflags", "+faststart",
           "-t", str(DURATION), str(VIDEO)]
    process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    cover_saved = False
    try:
        for i in range(int(FPS*DURATION)):
            t = i/FPS
            frame = make_frame(t, qr)
            if not cover_saved and 10.2 <= t < 10.2+1/FPS:
                frame.save(COVER, quality=93)
                cover_saved = True
            process.stdin.write(frame.tobytes())
    except BrokenPipeError:
        pass
    finally:
        if process.stdin:
            process.stdin.close()
    error = process.stderr.read().decode(errors="replace")
    code = process.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {error}")
    if not cover_saved:
        frame = make_frame(8.7, qr)
        frame.save(COVER, quality=93)
    print(f"Created {VIDEO}")
    print(f"Cover {COVER}")
    print(f"QR preview {QR_PREVIEW}")


if __name__ == "__main__":
    main()
