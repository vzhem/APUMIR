#!/usr/bin/env python3
"""Render the 25 s vertical TikTok cut in the approved APU VK post style.

Requires Pillow and imageio-ffmpeg (pip install pillow imageio-ffmpeg).
"""
from pathlib import Path
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
ASSETS = OUT / "assets"
W, H, FPS, DURATION = 1080, 1920, 25, 25
FRAMES = FPS * DURATION
NAVY = (7, 18, 39)
GOLD = (246, 202, 112)
PALE = (255, 245, 220)
MINT = (194, 224, 221)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
APK_URL = "https://p2p-relay.apuchat.workers.dev/update/apk"


def ease(v):
    v = max(0.0, min(1.0, v))
    return v * v * (3.0 - 2.0 * v)


def load_font(size, bold=False):
    return ImageFont.truetype(BOLD if bold else FONT, size)


def centered(draw, text, y, font, fill, cx=W // 2):
    box = draw.textbbox((0, 0), text, font=font)
    draw.text((cx - (box[2] - box[0]) / 2 - box[0], y), text, font=font, fill=fill)


def cover(image, size):
    if not isinstance(image, Image.Image):
        image = Image.open(image)
    image = image.convert("RGB")
    iw, ih = image.size
    ow, oh = size
    scale = max(ow / iw, oh / ih)
    image = image.resize((round(iw * scale), round(ih * scale)), Image.Resampling.LANCZOS)
    x = (image.width - ow) // 2
    y = (image.height - oh) // 2
    return image.crop((x, y, x + ow, y + oh))


def rounded_card(source, size, radius=28):
    card = cover(source, size).convert("RGBA")
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius, fill=255)
    card.putalpha(mask)
    return card


def main():
    bg = cover(Image.open(ASSETS / "hero-mesh-bg.png"), (W, H)).convert("RGBA")
    # Darken the mesh so the post artwork and white lettering read cleanly on phone screens.
    bg.alpha_composite(Image.new("RGBA", (W, H), (2, 9, 22, 90)))
    icon = Image.open(ROOT / "design/app-icon/apu-final-icon-mesh.png").convert("RGBA")
    icon.thumbnail((420, 420), Image.Resampling.LANCZOS)
    cards = [
        rounded_card(ROOT / "materials/vk-apu/funkciya-lichnye-soobshcheniya.png", (760, 1362)),
        rounded_card(ROOT / "materials/vk-apu/funkciya-gruppovye-chaty.png", (760, 1362)),
        rounded_card(ROOT / "materials/vk-apu/funkciya-faily.png", (760, 1362)),
    ]
    qr = Image.open(ASSETS / "apk-qr.png").convert("RGBA")
    # Keep the QR's modules crisp when enlarged for the final phone-readable card.
    qr = qr.resize((700, 700), Image.Resampling.NEAREST)
    qr_card = Image.new("RGBA", (780, 780), (255, 249, 232, 255))
    ImageDraw.Draw(qr_card).rounded_rectangle((0, 0, 779, 779), radius=34,
                                               outline=(*GOLD, 255), width=8)
    qr_card.alpha_composite(qr, (40, 40))

    f_hook = load_font(60, True)
    f_brand = load_font(178, True)
    f_kind = load_font(48)
    f_slogan = load_font(43, True)
    f_label = load_font(34, True)
    f_title = load_font(61, True)
    f_body = load_font(38)
    f_small = load_font(31)
    f_prompt = load_font(40, True)
    f_subtitle = load_font(29)

    # Reuse the Russian voiceover from the approved 25-second APU ad.
    audio = [
        ASSETS / "voice-intro-ru.mp3",
        ASSETS / "voice-f1-ru.mp3",
        ASSETS / "voice-f2-ru.mp3",
        ASSETS / "voice-f3-ru.mp3",
        ASSETS / "voice-qr-ru.mp3",
        ASSETS / "voice-social-ru.mp3",
    ]
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           *sum((["-i", str(p)] for p in audio), []),
           "-filter_complex",
           "[1:a]adelay=1900|1900[a1];[2:a]adelay=6500|6500[a2];"
           "[3:a]adelay=9000|9000[a3];[4:a]adelay=11500|11500[a4];"
           "[5:a]adelay=14200|14200[a5];[6:a]adelay=20800|20800[a6];"
           "[a1][a2][a3][a4][a5][a6]amix=inputs=6:duration=longest:normalize=0,volume=0.9[a]",
           "-map", "0:v", "-map", "[a]", "-c:v", "libx264", "-preset", "medium",
           "-crf", "20", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
           "-movflags", "+faststart", "-t", str(DURATION), str(OUT / "apu-tiktok-25s.mp4")]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)

    feature_starts = [5.8, 8.4, 10.9]
    feature_ends = [8.5, 11.0, 13.7]
    qr_start = 13.6
    for frame_no in range(FRAMES):
        t = frame_no / FPS
        frame = bg.copy()
        d = ImageDraw.Draw(frame)

        # Fast emotional hook and logo reveal, styled as a VK promo post.
        if t < 5.9:
            if t < 1.9:
                a = int(255 * ease(t / 0.35) * (1 - ease((t - 1.45) / 0.4)))
                centered(d, "КОМУ ДАВНО НЕ ПИСАЛИ?", 430, f_hook, (*PALE, a))
                centered(d, "Самое время напомнить о себе", 530, f_kind, (*MINT, a))
            # Fade icon and wordmark into center.
            brand_a = int(255 * ease((t - 1.65) / 0.7) * (1 - ease((t - 5.65) / 0.35)))
            if brand_a > 0:
                glow = Image.new("RGBA", (520, 520), (0, 0, 0, 0))
                gd = ImageDraw.Draw(glow)
                gd.ellipse((65, 65, 455, 455), fill=(225, 171, 61, 95))
                glow = glow.filter(ImageFilter.GaussianBlur(58))
                frame.alpha_composite(glow, (W // 2 - 260, 275))
                ic = icon.copy()
                ic.putalpha(ic.getchannel("A").point(lambda v: v * brand_a // 255))
                frame.alpha_composite(ic, (W // 2 - ic.width // 2, 330))
                centered(d, "APU", 800, f_brand, (*PALE, brand_a))
                centered(d, "мессенджер", 1020, f_kind, (*MINT, brand_a))
                centered(d, "Ближе друг к другу. Проще на связи.", 1120, f_slogan,
                         (*PALE, brand_a))
                # Gold rule, like the visual language of the VK cards.
                d.rounded_rectangle((W // 2 - 130, 1200, W // 2 + 130, 1207), radius=4,
                                    fill=(*GOLD, brand_a))

        # Three VK-style feature posts, one at a time, with a gentle push-in.
        for j, (start, end) in enumerate(zip(feature_starts, feature_ends)):
            if start <= t < end:
                alpha = ease((t - start) / 0.32) * ease((end - t) / 0.30)
                card = cards[j]
                # tiny movement signals a new post without obscuring its baked-in lettering
                scale = 1.0 + 0.012 * ease((t - start) / (end - start))
                cw, ch = int(card.width * scale), int(card.height * scale)
                moving = card.resize((cw, ch), Image.Resampling.LANCZOS)
                if alpha < 0.999:
                    moving.putalpha(moving.getchannel("A").point(lambda v: int(v * alpha)))
                y = int(250 + 35 * (1 - ease((t - start) / 0.35)))
                frame.alpha_composite(moving, ((W - cw) // 2, y))
                da = int(255 * alpha)
                # Small feed label above card for continuity and context.
                d.rounded_rectangle((200, 115, 880, 185), radius=35,
                                    fill=(8, 20, 43, int(220 * alpha)),
                                    outline=(*GOLD, da), width=2)
                centered(d, ["ЛИЧНЫЕ СООБЩЕНИЯ", "ОБЩЕНИЕ В ГРУППАХ", "ФАЙЛЫ И ОБНОВЛЕНИЯ"][j],
                         130, f_label, (*GOLD, da))
                break

        # QR is deliberately held on screen through the end, with plenty of quiet time
        # for a screenshot and a scan. Keep all call-to-action copy in the central safe area.
        if t >= qr_start:
            qalpha = ease((t - qr_start) / 0.42)
            qa = int(255 * qalpha)
            centered(d, "ПОПРОБУЙТЕ APU", 245, f_title, (*PALE, qa))
            centered(d, "Скачать приложение для Android", 330, f_kind, (*MINT, qa))
            if qa:
                q = qr_card.copy()
                q.putalpha(q.getchannel("A").point(lambda v: v * qa // 255))
                frame.alpha_composite(q, (W // 2 - q.width // 2, 470))
            centered(d, "СДЕЛАЙТЕ СКРИНШОТ", 1300, f_prompt, (*GOLD, qa))
            centered(d, "чтобы не потерять ссылку", 1355, f_kind, (*PALE, qa))
            centered(d, "Откройте камеру и наведите на QR-код", 1430,
                     f_small, (*PALE, qa))
            centered(d, "Подпишитесь • поставьте лайк", 1510,
                     f_small, (*MINT, qa))
            centered(d, "и поделитесь с другом", 1550, f_small, (*MINT, qa))
            centered(d, "APU — ближе друг к другу", 1630, f_slogan, (*PALE, qa))
            # URL is a readable fallback for the QR, positioned clear of TikTok controls.
            centered(d, "apu.clan.su/downloads/app-release.apk", 1700,
                     f_subtitle, (*MINT, qa))

        # Keep one opening cover and the final QR panel as handy still previews.
        if frame_no == 15:
            frame.convert("RGB").save(OUT / "apu-tiktok-cover.jpg", quality=92)
        elif frame_no == 620:
            frame.convert("RGB").save(OUT / "apu-tiktok-qr-preview.jpg", quality=94)
        proc.stdin.write(frame.convert("RGB").tobytes())

    proc.stdin.close()
    stderr = proc.stderr.read().decode(errors="replace")
    code = proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {stderr}")
    print(OUT / "apu-tiktok-25s.mp4")


if __name__ == "__main__":
    main()
