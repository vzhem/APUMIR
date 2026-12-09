#!/usr/bin/env python3
"""Render episode 6: interactive group polls in APU, with the cat voting too."""
from __future__ import annotations

import math
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw
import imageio_ffmpeg

from render_tiktok_episode4_group_photo import (
    W, H, FPS, NAVY, DEEP, GOLD, CREAM, TEAL, CORAL, WHITE, INK,
    centered, font, round_rect, ease, pop, confetti, draw_person, draw_cat,
    gradient, create_bgm,
)

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
VOICE = OUT / "apu-tiktok-episode6-polls-ru.mp3"
QR_PATH = OUT / "assets" / "apk-qr.png"
VIDEO = OUT / "apu-tiktok-episode6-polls-22s.mp4"
COVER = OUT / "apu-tiktok-episode6-polls-cover.jpg"
QR_PREVIEW = OUT / "apu-tiktok-episode6-polls-qr-preview.jpg"
SRT = OUT / "apu-tiktok-episode6-polls-ru.srt"
DURATION = 22.0


def background(t: float) -> Image.Image:
    frame = gradient().convert("RGBA")
    d = ImageDraw.Draw(frame)
    for i in range(18):
        x = (i * 97 + int(t * (130 + i % 4 * 18))) % (W + 90) - 45
        y = (i * 67 + int(t * 41)) % H
        length = 20 + i % 4 * 11
        d.line((x, y, x-length, y+8), fill=(*GOLD, 42 + i % 3 * 18), width=2)
    for i in range(22):
        x = (i * 149 + 31) % W
        y = (i * 89 + int(t * 20)) % H
        r = 1 + i % 3
        d.ellipse((x-r, y-r, x+r, y+r), fill=(*CREAM, 100 + i % 3 * 35))
    return frame


def draw_chat_burst(frame: Image.Image, t: float):
    d = ImageDraw.Draw(frame)
    # The frantic chat scroll is swept away by the poll card.
    for i, text in enumerate(("Пицца!", "Суши!", "А я за лапшу!", "Где голосуем?!")):
        entry = 2.4 + i * 0.32
        p = ease((t-entry)/0.38)
        if p <= 0:
            continue
        x = int((34 if i % 2 == 0 else 174) + (1-p)*(-230 if i % 2 == 0 else 230))
        y = 278 + i*73
        fill = (247, 249, 244, 245) if i % 2 == 0 else (221, 243, 227, 245)
        round_rect(d, (x, y, x+330, y+55), 18, fill, outline=(*GOLD, 220), width=2)
        d.text((x+16, y+14), text, font=font(18, True), fill=NAVY)
        d.ellipse((x+283, y+14, x+303, y+34), fill=CORAL if i % 2 else TEAL)
        d.ellipse((x+289, y+20, x+297, y+28), fill=CREAM)
    # One decisive swipe line closes the noisy chat.
    if 3.3 < t < 5.4:
        p = ease((t-3.3)/1.3)
        d.line((55, 672-int(145*p), 486, 632-int(145*p)), fill=(*GOLD, int(210*(1-p))), width=8)
        d.polygon([(486, 632-int(145*p)), (455, 613-int(145*p)), (461, 650-int(145*p))], fill=(*GOLD, int(210*(1-p))))


def draw_poll_card(frame: Image.Image, t: float):
    # A playful illustrative group-poll UI (not a literal screenshot).
    entrance = ease((t-4.5)/0.55)
    if entrance <= 0:
        return
    slide = int((1-entrance)*560)
    card = (35+slide, 196, 505+slide, 744)
    d = ImageDraw.Draw(frame)
    round_rect(d, card, 29, (250, 249, 242, 255), outline=GOLD, width=4)
    x0 = 35+slide
    d.rounded_rectangle((x0+2, 198, x0+468, 257), radius=25, fill=(12, 38, 76))
    d.rectangle((x0+2, 229, x0+468, 257), fill=(12, 38, 76))
    d.text((x0+20, 213), "ЧАТ ДРУЗЕЙ", font=font(16, True), fill=CREAM)
    # Active status ping.
    r = 5 + int(2*math.sin(t*12))
    d.ellipse((x0+428-r, 227-r, x0+428+r, 227+r), fill=TEAL)
    d.text((x0+23, 277), "Что закажем сегодня?", font=font(21, True), fill=NAVY)
    d.text((x0+23, 310), "Голосуй — и смотри, что выберут друзья", font=font(12), fill=(75, 88, 101))

    option_data = [
        ("ПИЦЦА", "🍕", 0.42, GOLD),
        ("СУШИ", "🍣", 0.33, TEAL),
        ("РЫБКА КОТУ", "🐟", 0.25, CORAL),
    ]
    reveal = ease((t-8.4)/0.85)
    multi_on = t >= 12.2
    cat_vote = ease((t-16.25)/0.75)
    for i, (label, emoji, share, color) in enumerate(option_data):
        y = 356 + i*101
        selected = (i in (0, 1) and multi_on and t < 16.25) or (i == 2 and t >= 16.25)
        round_rect(d, (x0+18, y, x0+452, y+79), 16,
                   (255, 255, 255, 255), outline=(*color, 190), width=2)
        # The progress fill smoothly wakes up only after votes arrive.
        bar_w = int((356*share) * reveal)
        if bar_w > 2:
            d.rounded_rectangle((x0+24, y+51, x0+24+bar_w, y+72), radius=10,
                                fill=(*color, int(72 + 110*reveal)))
        d.text((x0+33, y+15), label, font=font(17, True), fill=NAVY)
        # Checkbox animates to make the multi-select affordance explicit.
        bx, by = x0+401, y+19
        d.rounded_rectangle((bx, by, bx+27, by+27), radius=7,
                            fill=(*GOLD, 235) if selected else (245, 246, 241, 255),
                            outline=GOLD if selected else (146, 154, 160), width=2)
        if selected:
            d.line((bx+6, by+14, bx+12, by+20, bx+22, by+7), fill=WHITE, width=3)
        if reveal > 0.88:
            pct = int(round(share*100))
            d.text((x0+355, y+53), f"{pct}%", font=font(14, True), fill=NAVY)
    d.text((x0+21, 671), "3 варианта  ·  12 голосов", font=font(13, True), fill=(72, 83, 94))
    # Feature tags are real capabilities of group/channel polls.
    tag_y = 698
    tag_color = (12, 38, 76)
    round_rect(d, (x0+18, tag_y, x0+221, tag_y+31), 13, tag_color, outline=GOLD, width=1)
    centered(d, "НЕСКОЛЬКО ВАРИАНТОВ", tag_y+8, font(10, True), CREAM, cx=x0+119)
    if t >= 14.3:
        p = ease((t-14.3)/0.28)
        round_rect(d, (x0+233, tag_y, x0+452, tag_y+31), 13, (25, 83, 104), outline=TEAL, width=2)
        centered(d, "АНОНИМНЫЙ ОПРОС", tag_y+8, font(10, True), CREAM, cx=x0+342)
    # Count/percent results are shown only after votes, as in the product.
    if reveal > 0.05:
        d.text((x0+360, 671), "ИТОГИ", font=font(12, True), fill=(72, 83, 94))
    # Animated pointer taps both pizza and sushi to demonstrate multi-choice.
    if 10.7 <= t < 14.2:
        phase = (t-10.7)/1.35
        target_i = 0 if phase < 1 else 1
        local = phase if phase < 1 else phase-1
        px = x0+414
        py = 356 + target_i*101 + 32
        px += int(14*math.sin(local*math.pi))
        py -= int(36*math.sin(local*math.pi))
        d.ellipse((px-9, py-9, px+9, py+9), fill=CORAL, outline=WHITE, width=2)
        d.line((px+3, py+8, px+19, py+27), fill=CORAL, width=6)
        if local > 0.65:
            d.ellipse((px-23, py-23, px+23, py+23), outline=(*GOLD, 170), width=3)
    # Cat enters to nominate fish, then gets greedy and "votes" for the rest too.
    if t >= 15.7:
        p = pop((t-15.7)/0.65)
        cx = 437
        cy = int(796 - 20*min(p, 1.25) + 8*math.sin(t*10))
        draw_cat(d, cx, cy, t, 0.46, party=t > 17.3)
        d.ellipse((cx-68, cy-93, cx+68, cy+44), outline=GOLD, width=3)
        if t > 17.0:
            round_rect(d, (263, 799, 507, 838), 18, (7, 25, 57, 240), outline=GOLD, width=2)
            d.text((277, 810), "КОТ ГОЛОСУЕТ ЗА ВСЁ!", font=font(11, True), fill=CREAM)


def draw_opening(frame: Image.Image, t: float):
    d = ImageDraw.Draw(frame)
    # Chat bubbles collide on screen to make the hook active from frame one.
    for i, (txt, x, color) in enumerate((("ПИЦЦА?!", 18, GOLD), ("СУШИ?!", 287, TEAL))):
        p = pop((t*1.45 - i*0.15))
        width, height = 224, 96
        cx = int(x + (1-min(p,1.2))*(-220 if i == 0 else 220))
        y = 338 + (i*125) + int(9*math.sin(t*14+i))
        round_rect(d, (cx, y, cx+width, y+height), 24, (249, 248, 241, 250), outline=color, width=4)
        d.text((cx+17, y+22), txt, font=font(24, True), fill=NAVY)
        # Tiny spinning food doodle.
        d.ellipse((cx+170, y+20, cx+206, y+56), fill=color, outline=INK, width=2)
        d.arc((cx+179, y+27, cx+198, y+47), int(t*200), int(t*200)+250, fill=CREAM, width=3)
    centered(d, "СПОР В ЧАТЕ?", 190, font(31, True), CREAM)
    for i in range(5):
        x = 62+i*89
        yy = 594 + int(12*math.sin(t*10+i))
        d.line((x, yy, x-13, yy-20), fill=GOLD, width=4)
        d.line((x, yy, x+13, yy+7), fill=GOLD, width=4)


def draw_final(frame: Image.Image, qr: Image.Image, t: float):
    overlay = Image.new("RGBA", (W,H), (4, 12, 30, 94))
    frame.alpha_composite(overlay)
    d = ImageDraw.Draw(frame)
    confetti(d, t-19.0, 58)
    draw_person(d, 52, 875, TEAL, GOLD, t, 0.8, dancing=True, party_hat=True)
    draw_person(d, 488, 875, CORAL, GOLD, t, 2.2, dancing=True, party_hat=True, wink=True)
    draw_cat(d, 270, 703+int(12*math.sin(t*12)), t, 0.63, party=True)
    centered(d, "ГОЛОСУЙ ВМЕСТЕ С ДРУЗЬЯМИ", 58, font(22, True), CREAM)
    centered(d, "опросы в APU", 94, font(15, True), GOLD)
    card = Image.new("RGBA", (230,230), (255,252,241,255))
    cd = ImageDraw.Draw(card)
    cd.rounded_rectangle((0,0,229,229), radius=18, outline=GOLD, width=5)
    card.alpha_composite(qr.resize((196,196), Image.Resampling.NEAREST).convert("RGBA"), (17,17))
    bob = int(4*math.sin(t*4.2))
    frame.alpha_composite(card, (155, 174+bob))
    d = ImageDraw.Draw(frame)
    centered(d, "СКАНИРУЙ QR — СКАЧАЙ APU", 421, font(13, True), CREAM)
    centered(d, "ПОНРАВИЛСЯ КОТ? ПОСТАВЬ ЛАЙК!", 458, font(15, True), GOLD)
    centered(d, "apu.clan.su/downloads/app-release.apk", 485, font(9), TEAL)
    if not hasattr(draw_final, "preview_saved"):
        frame.convert("RGB").save(QR_PREVIEW, quality=95)
        draw_final.preview_saved = True


def caption(frame: Image.Image, text: str):
    if not text:
        return
    d = ImageDraw.Draw(frame)
    f = font(16, True)
    max_width = 480
    lines, current = [], ""
    for word in text.split():
        trial = (current + " " + word).strip()
        if d.textbbox((0,0), trial, font=f)[2] <= max_width:
            current = trial
        else:
            if current:
                lines.append(current)
            current = word
    if current:
        lines.append(current)
    box_h = 14 + len(lines)*23
    y = 841-box_h
    layer = Image.new("RGBA", (500, box_h), (4, 13, 32, 224))
    ImageDraw.Draw(layer).rounded_rectangle((0,0,499,box_h-1), radius=13, outline=(*GOLD,220), width=2)
    frame.alpha_composite(layer, (20,y))
    d = ImageDraw.Draw(frame)
    for i, line in enumerate(lines):
        centered(d, line, y+7+i*23, f, CREAM)


def cue(t: float) -> str:
    cues = [
        (0.0, 2.35, "Спор в чате: пицца или суши?"),
        (2.35, 5.35, "Не устраивай дебаты на сто сообщений!"),
        (5.35, 8.1, "В АПЮ запускаешь опрос —"),
        (8.1, 11.3, "друзья голосуют, и результаты сразу видны."),
        (11.3, 14.4, "В группе можно выбрать несколько ответов"),
        (14.4, 16.15, "или включить анонимность."),
        (16.15, 17.15, "Кот выбрал рыбку."),
        (17.15, 18.0, "И почему-то всё остальное тоже!"),
        (18.0, 19.15, "Понравился кот? Поставь лайк!"),
    ]
    return next((text for start,end,text in cues if start <= t < end), "")


def make_frame(t: float, qr: Image.Image) -> Image.Image:
    frame = background(t)
    if t < 5.0:
        draw_opening(frame, t)
        draw_chat_burst(frame, t)
    if 4.5 <= t < 19.35:
        draw_poll_card(frame, t)
    if t >= 19.25:
        draw_final(frame, qr, t)
    text = cue(t)
    if text and t < 19.2:
        caption(frame, text)
    if not hasattr(make_frame, "cover_saved") and 14.7 <= t < 14.7+1/FPS:
        frame.convert("RGB").save(COVER, quality=94)
        make_frame.cover_saved = True
    return frame.convert("RGB")


def main():
    if not VOICE.exists() or not QR_PATH.exists():
        raise SystemExit("Missing episode voice or APK QR asset")
    qr = Image.open(QR_PATH).convert("RGB")
    # SRT follows the selected voiceover; spoken brand uses Cyrillic while the logo stays APU.
    srt = """1\n00:00:00,000 --> 00:00:02,350\nСпор в чате: пицца или суши?\n\n2\n00:00:02,350 --> 00:00:05,350\nНе устраивай дебаты на сто сообщений!\n\n3\n00:00:05,350 --> 00:00:08,100\nВ АПЮ запускаешь опрос —\n\n4\n00:00:08,100 --> 00:00:11,300\nдрузья голосуют, и результаты сразу видны.\n\n5\n00:00:11,300 --> 00:00:14,400\nВ группе можно выбрать несколько ответов\n\n6\n00:00:14,400 --> 00:00:16,150\nили включить анонимность.\n\n7\n00:00:16,150 --> 00:00:17,150\nКот выбрал рыбку.\n\n8\n00:00:17,150 --> 00:00:18,000\nИ почему-то всё остальное тоже!\n\n9\n00:00:18,000 --> 00:00:19,150\nПонравился кот? Поставь лайк!\n"""
    SRT.write_text(srt, encoding="utf-8")
    bgm = Path("/tmp/apu-tiktok-episode6-bgm.wav")
    create_bgm(bgm)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    audio_filter = "[1:a]volume=1.0[voice];[2:a]volume=0.35[bg];[voice][bg]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0,alimiter=limit=0.95[a]"
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-i", str(VOICE), "-i", str(bgm), "-filter_complex", audio_filter,
           "-map", "0:v", "-map", "[a]", "-vf", "scale=1080:1920:flags=lanczos",
           "-c:v", "libx264", "-preset", "fast", "-crf", "19", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-movflags", "+faststart",
           "-t", str(DURATION), str(VIDEO)]
    process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        for i in range(int(FPS*DURATION)):
            process.stdin.write(make_frame(i/FPS, qr).tobytes())
    except BrokenPipeError:
        pass
    finally:
        if process.stdin:
            process.stdin.close()
    error = process.stderr.read().decode(errors="replace")
    code = process.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {error}")
    if not hasattr(make_frame, "cover_saved"):
        make_frame(9.7, qr).convert("RGB").save(COVER, quality=94)
    print(f"Created {VIDEO}")
    print(f"Cover {COVER}")
    print(f"QR preview {QR_PREVIEW}")
    print(f"Subtitles {SRT}")


if __name__ == "__main__":
    main()
