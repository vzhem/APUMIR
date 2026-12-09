#!/usr/bin/env python3
"""Render episode 4: the group photo fills the screen, then the cat steals the show.

Creates an original 9:16 H.264/AAC TikTok cut with procedural 2D animation,
Russian selected-voice narration, original synthetic backing music, and a final APK QR.
"""
from __future__ import annotations

from array import array
import math
import random
import subprocess
import wave
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, ImageOps
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
VOICE = OUT / "apu-tiktok-episode4-group-photo-ru.mp3"
QR_PATH = OUT / "assets" / "apk-qr.png"
VIDEO = OUT / "apu-tiktok-episode4-group-photo-26s.mp4"
COVER = OUT / "apu-tiktok-episode4-group-photo-cover.jpg"
QR_PREVIEW = OUT / "apu-tiktok-episode4-group-photo-qr-preview.jpg"
SRT = OUT / "apu-tiktok-episode4-group-photo-ru.srt"
W, H, FPS, DURATION = 540, 960, 25, 26.0

NAVY = (8, 25, 57)
DEEP = (5, 15, 37)
BLUE = (27, 83, 151)
GOLD = (246, 194, 82)
CREAM = (255, 246, 224)
TEAL = (88, 186, 174)
CORAL = (248, 119, 113)
WHITE = (255, 255, 255)
INK = (27, 31, 38)
FONT_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(x: float) -> float:
    return max(0.0, min(1.0, x))


def ease(x: float) -> float:
    x = clamp(x)
    return x * x * (3.0 - 2.0 * x)


def pop(x: float) -> float:
    """Springy overshoot used for taps, zooms and the cat reveal."""
    x = clamp(x)
    c = 1.65
    return 1 + (c + 1) * (x - 1) ** 3 + c * (x - 1) ** 2 if x > 0 else 0.0


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(BOLD_PATH if bold else FONT_PATH, size)


def centered(draw: ImageDraw.ImageDraw, text: str, y: int, f, fill, cx: int = W // 2):
    box = draw.textbbox((0, 0), text, font=f, stroke_width=0)
    draw.text((cx - (box[2] - box[0]) / 2 - box[0], y), text, font=f, fill=fill)


def round_rect(draw, xy, radius, fill, outline=None, width=1):
    draw.rounded_rectangle(xy, radius=radius, fill=fill, outline=outline, width=width)


def gradient() -> Image.Image:
    image = Image.new("RGB", (W, H))
    pixels = image.load()
    for y in range(H):
        p = y / (H - 1)
        if p < 0.65:
            q = p / 0.65
            c = tuple(int(NAVY[k] * (1 - q) + BLUE[k] * q * 0.36) for k in range(3))
        else:
            q = (p - 0.65) / 0.35
            c = tuple(int((NAVY[k] * 0.77) * (1 - q) + DEEP[k] * q) for k in range(3))
        for x in range(W):
            pixels[x, y] = c
    return image


def draw_person(draw: ImageDraw.ImageDraw, cx: int, ground: int, shirt, accent,
                t: float, phase: float = 0.0, dancing: bool = False,
                party_hat: bool = False, wink: bool = False):
    bounce = int((14 if dancing else 4) * math.sin(t * 8.4 + phase))
    lean = int((10 if dancing else 3) * math.sin(t * 5.1 + phase))
    cx += lean
    head_y = ground - 164 + bounce
    # Legs and bright shoes.
    stride = int((26 if dancing else 4) * math.sin(t * 8 + phase))
    draw.line((cx - 22, ground - 70 + bounce, cx - 29 - stride, ground - 22), fill=shirt, width=18)
    draw.line((cx + 22, ground - 70 + bounce, cx + 29 + stride, ground - 22), fill=shirt, width=18)
    draw.ellipse((cx - 51 - stride, ground - 31, cx - 17 - stride, ground - 12), fill=accent, outline=INK, width=2)
    draw.ellipse((cx + 17 + stride, ground - 31, cx + 51 + stride, ground - 12), fill=accent, outline=INK, width=2)
    # Body.
    round_rect(draw, (cx - 49, ground - 145 + bounce, cx + 49, ground - 62 + bounce), 27, shirt, INK, 3)
    draw.arc((cx - 21, ground - 121 + bounce, cx + 20, ground - 90 + bounce), 195, 345, fill=accent, width=5)
    # Wave both hands in the final party.
    arm_swing = int(42 * math.sin(t * 9 + phase)) if dancing else 0
    left_end = (cx - 88, ground - 138 + bounce - arm_swing)
    right_end = (cx + 88, ground - 139 + bounce + arm_swing)
    draw.line([(cx - 37, ground - 127 + bounce), (cx - 62, ground - 112 + bounce), left_end], fill=shirt, width=17, joint="curve")
    draw.line([(cx + 37, ground - 127 + bounce), (cx + 62, ground - 112 + bounce), right_end], fill=shirt, width=17, joint="curve")
    for ex, ey in (left_end, right_end):
        draw.ellipse((ex - 10, ey - 10, ex + 10, ey + 10), fill=(255, 225, 193), outline=INK, width=2)
    # Big round head and simple expressive face.
    r = 48
    draw.ellipse((cx - r, head_y - r, cx + r, head_y + r), fill=(255, 230, 198), outline=INK, width=3)
    if accent == GOLD:
        draw.arc((cx - 12, head_y - r - 10, cx + 20, head_y - r + 21), 190, 495, fill=GOLD, width=8)
    eye_y = head_y - 4
    draw.ellipse((cx - 19, eye_y - 3, cx - 12, eye_y + 6), fill=INK)
    if wink:
        draw.arc((cx + 8, eye_y - 5, cx + 23, eye_y + 8), 185, 350, fill=INK, width=3)
    else:
        draw.ellipse((cx + 13, eye_y - 3, cx + 20, eye_y + 6), fill=INK)
    mouth = int(4 + 7 * max(0, math.sin(t * 7 + phase)))
    draw.ellipse((cx - 7, head_y + 16, cx + 9, head_y + 16 + mouth), fill=(116, 48, 51))
    if party_hat:
        draw.polygon([(cx - 28, head_y - 37), (cx + 27, head_y - 37), (cx + 4, head_y - 96 - int(6 * math.sin(t * 10 + phase)))], fill=accent, outline=INK)
        draw.ellipse((cx - 2, head_y - 103, cx + 11, head_y - 90), fill=CREAM, outline=INK, width=1)
    if dancing and int(t * 5 + phase) % 4 == 0:
        draw.arc((cx - 26, head_y + 9, cx + 27, head_y + 38), 8, 171, fill=INK, width=3)


def draw_cat(draw: ImageDraw.ImageDraw, cx: int, cy: int, t: float,
             scale: float = 1.0, party: bool = False):
    s = scale
    bounce = int(12 * math.sin(t * 9.5)) if party else int(3 * math.sin(t * 3))
    cy += bounce
    # Tail curls like a question mark.
    draw.arc((cx + 36*s, cy + 6*s, cx + 122*s, cy + 113*s), 185, 480, fill=(249, 165, 70), width=max(3, int(9*s)))
    # Ears behind the head.
    draw.polygon([(cx - 54*s, cy - 27*s), (cx - 45*s, cy - 95*s), (cx - 4*s, cy - 48*s)], fill=(245, 173, 91), outline=INK)
    draw.polygon([(cx + 4*s, cy - 49*s), (cx + 45*s, cy - 95*s), (cx + 57*s, cy - 24*s)], fill=(245, 173, 91), outline=INK)
    draw.ellipse((cx - 62*s, cy - 57*s, cx + 62*s, cy + 63*s), fill=(248, 188, 108), outline=INK, width=max(2, int(4*s)))
    # Tiny stripes, nose, whiskers.
    for j in (-28, 0, 28):
        draw.arc((cx + j*s - 10*s, cy - 49*s, cx + j*s + 10*s, cy - 22*s), 180, 360, fill=(177, 101, 55), width=max(2, int(3*s)))
    if party:
        # Oversized silly sunglasses.
        draw.rounded_rectangle((cx - 47*s, cy - 7*s, cx - 3*s, cy + 20*s), radius=int(7*s), fill=(16, 34, 62), outline=GOLD, width=max(2, int(3*s)))
        draw.rounded_rectangle((cx + 3*s, cy - 7*s, cx + 47*s, cy + 20*s), radius=int(7*s), fill=(16, 34, 62), outline=GOLD, width=max(2, int(3*s)))
        draw.line((cx - 3*s, cy + 2*s, cx + 3*s, cy + 2*s), fill=GOLD, width=max(2, int(3*s)))
    else:
        draw.ellipse((cx - 32*s, cy - 8*s, cx - 21*s, cy + 8*s), fill=INK)
        draw.ellipse((cx + 21*s, cy - 8*s, cx + 32*s, cy + 8*s), fill=INK)
    draw.polygon([(cx - 7*s, cy + 15*s), (cx + 8*s, cy + 15*s), (cx, cy + 25*s)], fill=(224, 93, 101), outline=INK)
    # Gigantic grin.
    draw.arc((cx - 25*s, cy + 17*s, cx + 27*s, cy + 52*s), 5, 175, fill=INK, width=max(3, int(4*s)))
    draw.line((cx - 45*s, cy + 24*s, cx - 73*s, cy + 19*s), fill=CREAM, width=max(2, int(2*s)))
    draw.line((cx + 45*s, cy + 24*s, cx + 73*s, cy + 19*s), fill=CREAM, width=max(2, int(2*s)))
    if party:
        hat_y = cy - 64*s
        draw.polygon([(cx - 18*s, hat_y), (cx + 18*s, hat_y), (cx + 6*s, hat_y - 57*s)], fill=CORAL, outline=INK)
        draw.ellipse((cx + 1*s, hat_y - 64*s, cx + 13*s, hat_y - 52*s), fill=CREAM)
    # Paws wave, the gag is that the cat looks very pleased with itself.
    paw = int(20 * math.sin(t * 13)) if party else 0
    draw.ellipse((cx - 75*s, cy + 54*s - paw, cx - 42*s, cy + 87*s - paw), fill=(248, 188, 108), outline=INK, width=max(2, int(3*s)))
    draw.ellipse((cx + 42*s, cy + 54*s + paw, cx + 75*s, cy + 87*s + paw), fill=(248, 188, 108), outline=INK, width=max(2, int(3*s)))


def make_photo() -> Image.Image:
    im = gradient()
    d = ImageDraw.Draw(im)
    # Evening skyline, a few windows, and a warm arch make the group shot feel like a keepsake.
    for x, width, height in [(0, 65, 240), (67, 55, 315), (126, 71, 215), (345, 66, 255), (414, 64, 325), (480, 60, 232)]:
        d.rectangle((x, 355-height, x+width, 355), fill=(17, 51, 96))
        for yy in range(365-height, 345, 34):
            for xx in range(x+12, x+width-6, 22):
                d.rounded_rectangle((xx, yy, xx+7, yy+11), radius=2, fill=(238, 190, 84))
    d.ellipse((45, 220, 495, 680), outline=(233, 177, 79), width=5)
    for j in range(19):
        x = (j * 79 + 31) % W
        y = 180 + (j * 61) % 385
        r = 2 + j % 3
        d.ellipse((x-r, y-r, x+r, y+r), fill=GOLD)
    # Park floor and photo-shoot mat.
    d.rectangle((0, 640, W, H), fill=(17, 49, 78))
    d.ellipse((23, 710, 520, 905), fill=(23, 66, 93), outline=(238, 198, 111), width=3)
    # Three friends gather closely around the camera.
    draw_person(d, 114, 706, TEAL, (113, 223, 205), 1.0, 0.7, wink=True)
    draw_person(d, 270, 708, NAVY, GOLD, 1.0, 1.9)
    draw_person(d, 425, 706, CORAL, (255, 211, 132), 1.0, 3.2, wink=True)
    # Cat is nearly hidden behind shoulders, a visual setup for the final reveal.
    draw_cat(d, 272, 597, 0, 0.70, party=False)
    # Foreground ribbon, stars, camera flash decorations.
    for x, y in [(61, 640), (468, 631), (54, 768), (474, 772)]:
        d.regular_polygon((x, y, 12), n_sides=4, rotation=45, fill=GOLD)
    return im


def draw_chat_ui(base: Image.Image, photo: Image.Image, t: float):
    d = ImageDraw.Draw(base)
    # UI shown as an illustrative app screen, not as a literal screenshot.
    round_rect(d, (28, 105, 512, 855), 38, (248, 247, 241), outline=GOLD, width=4)
    d.rectangle((30, 145, 510, 244), fill=(12, 39, 78))
    d.text((54, 163), "‹", font=font(38, True), fill=CREAM)
    d.ellipse((106, 158, 169, 221), fill=GOLD, outline=CREAM, width=3)
    d.ellipse((119, 171, 156, 208), fill=(255, 230, 198), outline=INK, width=2)
    d.ellipse((131, 184, 136, 189), fill=INK); d.ellipse((143, 184, 148, 189), fill=INK)
    d.arc((132, 190, 148, 201), 0, 180, fill=INK, width=2)
    d.text((184, 163), "Наша компания", font=font(20, True), fill=CREAM)
    d.text((184, 194), "12 участников", font=font(13), fill=(190, 214, 235))
    # Message bubbles around the shared photo.
    round_rect(d, (58, 278, 354, 326), 18, (229, 237, 242))
    d.text((76, 291), "Ну что, кто на фото?", font=font(15), fill=INK)
    round_rect(d, (171, 345, 474, 405), 18, (218, 238, 222))
    d.text((190, 358), "Я там моргнул 😅", font=font(15), fill=INK)
    # Photo thumbnail with gentle side-to-side wiggle.
    thumb = ImageOps.fit(photo, (260, 314), centering=(0.5, 0.57))
    mask = Image.new("L", thumb.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, thumb.width-1, thumb.height-1), radius=19, fill=255)
    thumb = thumb.convert("RGBA")
    thumb.putalpha(mask)
    x = 111 + int(6 * math.sin(t * 6))
    base.paste(thumb, (x, 431), thumb)
    # Tap pointer and ripple.
    if 1.3 <= t <= 4.0:
        progress = clamp((t - 1.3) / 1.1)
        px, py = x + 216, 605
        radius = 17 + int(28 * ((t * 1.8) % 1))
        alpha = int(200 * (1 - ((t * 1.8) % 1)))
        d.ellipse((px-radius, py-radius, px+radius, py+radius), outline=(246, 194, 82, alpha), width=4)
        d.ellipse((px-8, py-8, px+8, py+8), fill=GOLD)
        if progress > 0.5:
            d.text((75, 770), "ТАП!", font=font(24, True), fill=(195, 116, 25))
    round_rect(d, (58, 784, 480, 830), 20, (235, 237, 238))
    d.text((82, 797), "Сообщение…", font=font(14), fill=(108, 115, 125))


def photo_card(photo: Image.Image, t: float) -> Image.Image:
    """Spring the thumbnail into a full-screen group portrait."""
    progress = ease((t - 3.3) / 2.15)
    size_w = int(270 + (W - 270) * progress)
    size_h = int(410 + (H - 410) * progress)
    pic = ImageOps.fit(photo, (size_w, size_h), centering=(0.5, 0.53))
    rounded = Image.new("RGBA", (size_w, size_h), (0, 0, 0, 0))
    mask = Image.new("L", (size_w, size_h), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size_w-1, size_h-1), radius=max(0, int(28*(1-progress))), fill=255)
    rounded.paste(pic, (0, 0), mask)
    frame = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    x = (W - size_w) // 2
    y = int(292 + (0 - 292) * progress)
    # Animated gold flash behind the enlarging picture.
    flash = int(45 * (1 - progress))
    shadow = Image.new("RGBA", (size_w+40, size_h+40), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((12, 12, size_w+27, size_h+27), radius=34, fill=(0, 0, 0, 100))
    frame.alpha_composite(shadow, (x-20, y-20))
    frame.alpha_composite(rounded, (x, y))
    if progress < 0.96:
        d = ImageDraw.Draw(frame)
        d.rounded_rectangle((x-flash, y-flash, x+size_w+flash, y+size_h+flash), radius=34, outline=(*GOLD, int(220*(1-progress))), width=5)
    return frame


def pan_photo(photo: Image.Image, t: float) -> Image.Image:
    zoom = 1.0 + 0.22 * ease((t - 5.3) / 11.5)
    cw, ch = int(W / zoom), int(H / zoom)
    # Pan from the wide group to the hidden cat, then settle at the center.
    focus_x = 0.49 + 0.025 * math.sin(t * 0.7)
    focus_y = 0.50 + 0.03 * math.sin(t * 0.55)
    left = max(0, min(W-cw, int(focus_x * W - cw/2)))
    top = max(0, min(H-ch, int(focus_y * H - ch/2)))
    return photo.crop((left, top, left+cw, top+ch)).resize((W, H), Image.Resampling.LANCZOS)


def draw_caption(frame: Image.Image, text: str):
    d = ImageDraw.Draw(frame)
    f = font(18, True)
    max_w = 474
    words = text.split()
    lines, current = [], ""
    for word in words:
        proposal = (current + " " + word).strip()
        if d.textbbox((0,0), proposal, font=f)[2] <= max_w:
            current = proposal
        else:
            if current: lines.append(current)
            current = word
    if current: lines.append(current)
    line_h = 25
    box_h = 16 + line_h * len(lines)
    y = 746 - box_h//2
    overlay = Image.new("RGBA", (500, box_h), (4, 13, 32, 213))
    ImageDraw.Draw(overlay).rounded_rectangle((0,0,499,box_h-1), radius=14, outline=(*GOLD, 210), width=2)
    frame.alpha_composite(overlay, (20, y))
    d = ImageDraw.Draw(frame)
    for i,line in enumerate(lines):
        centered(d, line, y + 8 + i*line_h, f, CREAM)


def confetti(d: ImageDraw.ImageDraw, t: float, count: int = 42):
    palette = [GOLD, TEAL, CORAL, CREAM, (129, 176, 238)]
    for i in range(count):
        x0 = (i * 137 + 53) % W
        speed = 125 + (i % 7) * 25
        y = int(((t * speed + i * 79) % (H + 140)) - 70)
        x = int(x0 + 24 * math.sin(t * 5 + i)) % W
        c = palette[i % len(palette)]
        if i % 3 == 0:
            d.ellipse((x-3,y-4,x+3,y+4), fill=c)
        else:
            d.polygon([(x-4,y-5),(x+4,y-3),(x+2,y+5),(x-5,y+3)], fill=c)


def long_title_overlay(frame: Image.Image, t: float):
    d = ImageDraw.Draw(frame)
    slide = int(560 * (1 - ease((t - 11.4) / 0.65)))
    round_rect(d, (18-slide, 95, 522-slide, 166), 20, (7, 25, 54), outline=GOLD, width=2)
    d.ellipse((30-slide, 108, 75-slide, 153), fill=GOLD)
    d.text((88-slide, 119), "Самая дружная компания", font=font(16, True), fill=CREAM)
    d.text((88-slide, 141), "всего города", font=font(12), fill=TEAL)
    centered(d, "И ДЛИННОЕ НАЗВАНИЕ ПОМЕЩАЕТСЯ", 194, font(17, True), GOLD)


def subtitle_for(t: float) -> str:
    cues = [
        (0.0, 2.4, "Групповое фото в АПЮ"),
        (2.4, 5.0, "теперь можно открыть на весь экран!"),
        (5.0, 8.1, "Нажми на аватар — и вся компания уже рядом."),
        (8.1, 10.9, "Вот кто моргнул, кто притащил торт,"),
        (10.9, 12.4, "а кто… кот?!"),
        (12.4, 15.9, "Длинное название группы тоже помещается в шапке."),
        (15.9, 19.1, "Апю — когда даже аватар собирает всех вместе!"),
        (19.1, 20.5, "А кот? Он теперь главный админ!"),
    ]
    return next((text for start,end,text in cues if start <= t < end), "")


def create_bgm(path: Path):
    """Small original toybox-style backing bed; no sampled/copyrighted audio."""
    rate = 44100
    total = int(rate * DURATION)
    rng = random.Random(19)
    # Cheerful C-major pentatonic plucks, a soft walking bass, kick and tiny claps.
    melody = [523.25, 659.25, 783.99, 659.25, 587.33, 783.99, 880.00, 783.99,
              523.25, 659.25, 783.99, 1046.5, 880.00, 783.99, 659.25, 587.33]
    beats = 0.48
    samples = array("h")
    for n in range(total):
        t = n / rate
        beat_index = int(t / beats)
        phase = t % beats
        step = int(phase / (beats / 2))
        local = phase % (beats / 2)
        f = melody[(beat_index * 2 + step) % len(melody)]
        env = math.exp(-local * 16.0)
        pluck = (math.sin(2*math.pi*f*local) + 0.28*math.sin(2*math.pi*f*2*local)) * env * 0.048
        bass_phase = t % beats
        bass = math.sin(2*math.pi*130.81*bass_phase) * math.exp(-bass_phase*5.5) * 0.035
        kick_phase = t % beats
        kick_freq = 95 - 45 * min(1.0, kick_phase / 0.11)
        kick = math.sin(2*math.pi*kick_freq*kick_phase) * math.exp(-kick_phase*28) * 0.055
        clap_phase = t % (beats*2)
        clap = 0.0
        if beats*0.95 < clap_phase < beats*1.02:
            noise = rng.uniform(-1, 1)
            clap = noise * math.exp(-(clap_phase-beats*0.95)*110) * 0.014
        # Soft bell on the punchline and little sparkle on the final QR reveal.
        bell = 0.0
        for at, freq in ((17.2, 1046.5), (18.1, 1318.5), (21.0, 1568.0), (21.22, 2093.0)):
            dt = t - at
            if 0 <= dt < 0.45:
                bell += math.sin(2*math.pi*freq*dt) * math.exp(-dt*8) * 0.045
        fade = min(1.0, (DURATION-t)/0.75)
        value = max(-0.23, min(0.23, (pluck + bass + kick + clap + bell) * max(0,fade)))
        samples.append(int(value * 32767))
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(rate)
        wav.writeframes(samples.tobytes())


def frame_at(t: float, photo: Image.Image, qr: Image.Image, bg: Image.Image) -> Image.Image:
    if t < 3.3:
        frame = bg.copy()
        d = ImageDraw.Draw(frame)
        centered(d, "ЭЙ, КТО ТУТ МОРГНУЛ?", 35, font(25, True), GOLD)
        draw_chat_ui(frame, photo, t)
        if t > 0.3:
            # Tiny avatar radiates toward the viewer, then the screen gives way to the portrait.
            pulse = int(20 + 8 * (0.5 + 0.5 * math.sin(t * 8)))
            d.ellipse((118-pulse, 171-pulse, 157+pulse, 210+pulse), outline=GOLD, width=3)
    elif t < 5.7:
        frame = bg.copy().convert("RGBA")
        frame.alpha_composite(photo_card(photo, t))
        d = ImageDraw.Draw(frame)
        if t < 4.2:
            centered(d, "ТАП — И ФОТО РАСТЁТ!", 79, font(24, True), GOLD)
        frame = frame.convert("RGB")
    else:
        frame = pan_photo(photo, t).convert("RGBA")
        if t < 11.5:
            centered(ImageDraw.Draw(frame), "ВСЯ КОМПАНИЯ — НА ВЕСЬ ЭКРАН!", 70, font(20, True), CREAM)
            # Focus ring sweeps to highlight the details in the portrait.
            p = 0.5 + 0.5 * math.sin(t * 2.4)
            x = 75 + int(390 * ((t-5.7) / 5.8))
            y = 475 + int(55 * math.sin(t * 1.7))
            ImageDraw.Draw(frame).ellipse((x-42, y-42, x+42, y+42), outline=(*GOLD, int(130+100*p)), width=4)
        if 11.5 <= t < 16.6:
            long_title_overlay(frame, t)
            # The group avatar wiggles as if the long title just snapped into view.
            d = ImageDraw.Draw(frame)
            for k in range(3):
                r = 55 + int((t*55 + k*43) % 78)
                alpha = int(120 * (1 - ((t*55 + k*43) % 78) / 78))
                d.arc((W//2-r, 444-r, W//2+r, 444+r), 195, 345, fill=(*GOLD, alpha), width=3)
        if 16.6 <= t < 20.8:
            # Cat springs into the foreground and steals the group portrait.
            frame = frame.convert("RGBA")
            d = ImageDraw.Draw(frame)
            confetti(d, t-16.6, 28)
            progress = pop((t - 16.6) / 0.9)
            scale = 0.08 + 0.82 * min(1.0, progress)
            cy = int(540 - 48 * (1 - ease((t-16.6)/1.2)) + 12*math.sin(t*12))
            draw_cat(d, 272, cy, t, scale, party=t>18.3)
            if t > 18.0:
                round_rect(d, (104, 281, 438, 330), 18, (255, 248, 225), outline=GOLD, width=3)
                centered(d, "Я ТУТ! Я ГЛАВНЫЙ АДМИН!", 295, font(14, True), NAVY)
            centered(d, "АПЮ: ФОТО, КОТОРОЕ СОБИРАЕТ ВСЕХ", 92, font(17, True), CREAM)
            frame = frame.convert("RGB")
        if t >= 20.8:
            frame = frame.convert("RGBA")
            # Party behind the QR stays animated: bobbing friends, spinning confetti and a smug cat.
            overlay = Image.new("RGBA", (W,H), (3, 13, 32, 80))
            frame.alpha_composite(overlay)
            d = ImageDraw.Draw(frame)
            confetti(d, t-20.8, 62)
            # Peekaboo friends on both sides of the QR card.
            draw_person(d, 78, 790, TEAL, GOLD, t, 1.1, dancing=True, party_hat=True)
            draw_person(d, 461, 790, CORAL, GOLD, t, 2.4, dancing=True, party_hat=True, wink=True)
            draw_cat(d, 270, 514 + int(10*math.sin(t*10)), t, 0.75, party=True)
            # QR is centered, high contrast, and held for over five seconds.
            centered(d, "ОТКРОЙ ФОТО ГРУППЫ В АПЮ", 76, font(23, True), CREAM)
            centered(d, "и найди того самого кота!", 113, font(17, True), GOLD)
            card = Image.new("RGBA", (258, 258), (255, 252, 241, 255))
            cd = ImageDraw.Draw(card)
            cd.rounded_rectangle((0,0,257,257), radius=22, outline=GOLD, width=5)
            code = qr.resize((222,222), Image.Resampling.NEAREST)
            card.alpha_composite(code.convert("RGBA"), (18,18))
            # Card does a tiny buoyant bob while preserving QR geometry.
            card_y = 276 + int(5*math.sin(t*4))
            frame.alpha_composite(card, (141, card_y))
            d = ImageDraw.Draw(frame)
            centered(d, "СКАНИРУЙ QR И ПРИСОЕДИНЯЙСЯ", 567, font(15, True), CREAM)
            centered(d, "apu.clan.su/downloads/app-release.apk", 596, font(9), TEAL)
            # A last gag: the cat's admin crown bounces over the card edge.
            d.polygon([(248, 252), (261, 226-int(4*math.sin(t*8))), (275, 252), (290, 229), (305, 252)], fill=GOLD)
            frame = frame.convert("RGB")

    text = subtitle_for(t)
    if text:
        frame = frame.convert("RGBA")
        draw_caption(frame, text)
        frame = frame.convert("RGB")
    if t >= 20.8:
        # The QR preview remains clean enough to scan; no subtitle overlays it.
        frame.convert("RGB").save(QR_PREVIEW, quality=94)
    return frame.convert("RGB")


def main():
    if not VOICE.exists() or not QR_PATH.exists():
        raise SystemExit(f"Missing voice or QR asset: {VOICE if not VOICE.exists() else QR_PATH}")
    OUT.mkdir(parents=True, exist_ok=True)
    photo = make_photo()
    qr = Image.open(QR_PATH).convert("RGB")
    bg = gradient()
    bgm = Path("/tmp/apu-tiktok-episode4-bgm.wav")
    create_bgm(bgm)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    filter_audio = "[1:a]volume=1.0[voice];[2:a]volume=0.48[bg];[voice][bg]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0,alimiter=limit=0.95[a]"
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-i", str(VOICE), "-i", str(bgm), "-filter_complex", filter_audio,
           "-map", "0:v", "-map", "[a]", "-vf", "scale=1080:1920:flags=lanczos",
           "-c:v", "libx264", "-preset", "fast", "-crf", "19", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-movflags", "+faststart",
           "-t", str(DURATION), str(VIDEO)]
    process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    cover_saved = qr_saved = False
    try:
        for i in range(int(FPS * DURATION)):
            t = i / FPS
            frame = frame_at(t, photo, qr, bg)
            if not cover_saved and 7.2 <= t < 7.2 + 1/FPS:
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
        frame_at(7.2, photo, qr, bg).save(COVER, quality=93)
    print(f"Created {VIDEO}")
    print(f"Cover {COVER}")
    print(f"QR preview {QR_PREVIEW}")


if __name__ == "__main__":
    main()
