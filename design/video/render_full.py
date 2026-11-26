#!/usr/bin/env python3
"""Render the full 15-second APU YouTube ad (draft, for review)."""

from pathlib import Path
import subprocess

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
A = OUT / "assets"
W, H = 1920, 1080
FPS, DURATION = 30, 15.0
N = int(FPS * DURATION)

F_REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
F_BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
GOLD, MINT, PAPER = (244, 198, 79), (188, 233, 219), (246, 251, 248)
APK_URL = "https://p2p-relay.apuchat.workers.dev/update/apk"


def c01(x):
    return max(0.0, min(1.0, x))


def ease(x):
    x = c01(x)
    return 1 - (1 - x) ** 3


def lerp(a, b, t):
    return a + (b - a) * t


def fade(img, k):
    if k >= 0.999:
        return img
    out = img.copy()
    out.putalpha(out.getchannel("A").point(lambda p: int(p * k)))
    return out


def rounded(path, size, radius):
    src = Image.open(path).convert("RGB")
    tw, th = size
    ratio = tw / th
    w, h = src.size
    if w / h > ratio:
        nw = int(h * ratio)
        src = src.crop(((w - nw) // 2, 0, (w + nw) // 2, h))
    else:
        nh = int(w / ratio)
        src = src.crop((0, (h - nh) // 2, w, (h + nh) // 2))
    im = src.resize(size, Image.LANCZOS).convert("RGBA")
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius=radius, fill=255)
    im.putalpha(mask)
    border = Image.new("RGBA", size, (0, 0, 0, 0))
    ImageDraw.Draw(border).rounded_rectangle(
        (1, 1, size[0] - 2, size[1] - 2), radius=radius, outline=(*GOLD, 120), width=2
    )
    im.alpha_composite(border)
    return im


def glow(size):
    im = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    p = int(size * 0.18)
    ImageDraw.Draw(im).ellipse((p, p, size - p, size - p), fill=(*GOLD, 105))
    return im.filter(ImageFilter.GaussianBlur(int(size * 0.10)))


def centered(d, text, y, font, color, alpha=255):
    if alpha <= 0:
        return
    bb = d.textbbox((0, 0), text, font=font)
    d.text(((W - (bb[2] - bb[0])) // 2 - bb[0], y), text, font=font, fill=(*color, alpha))


def main():
    ffmpeg = subprocess.check_output(
        [str(ROOT / ".venv/bin/python"), "-c",
         "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())"], text=True
    ).strip()
    bg_big = Image.open(A / "hero-mesh-bg.png").convert("RGB").resize(
        (int(W * 1.10), int(H * 1.10)), Image.LANCZOS
    )
    icon = Image.open(ROOT / "design/app-icon/apu-final-icon-mesh.png").convert("RGBA")
    icon = icon.resize((330, 330), Image.LANCZOS)
    m = Image.new("L", icon.size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, 329, 329), radius=74, fill=255)
    icon.putalpha(m.filter(ImageFilter.GaussianBlur(7)))
    g = glow(700)

    small_cards = [
        rounded(ROOT / "release-upload/store/screenshots/direct-chat.png", (240, 534), 26),
        rounded(ROOT / "release-upload/store/screenshots/group-topics.png", (240, 534), 26),
        rounded(ROOT / "release-upload/store/screenshots/chat-list.png", (240, 534), 26),
    ]
    big_cards = [
        rounded(ROOT / "release-upload/store/screenshots/direct-chat.png", (310, 690), 30),
        rounded(ROOT / "release-upload/store/screenshots/group-topics.png", (310, 690), 30),
        rounded(ROOT / "release-upload/store/screenshots/chat-list.png", (310, 690), 30),
    ]
    labels = ["Личные чаты", "Сообщества", "Файлы"]
    starts = [0.0, 0.18, 0.36]
    targets = [(430, 585), (960, 555), (1490, 585)]
    rots = [-8, 0, 8]

    feat = [
        ("Личные чаты", "Переписки с близкими"),
        ("Сообщества", "Группы и каналы по интересам"),
        ("Файлы и обновления", "Нужные файлы и новые версии APU"),
    ]
    f_label = ImageFont.truetype(F_REG, 27)
    f_apu = ImageFont.truetype(F_BOLD, 152)
    f_kind = ImageFont.truetype(F_REG, 37)
    f_tag = ImageFont.truetype(F_REG, 45)
    f_title = ImageFont.truetype(F_BOLD, 64)
    f_body = ImageFont.truetype(F_REG, 37)
    f_cta = ImageFont.truetype(F_BOLD, 88)
    f_sub = ImageFont.truetype(F_REG, 38)
    f_hint = ImageFont.truetype(F_REG, 34)
    f_url = ImageFont.truetype(F_REG, 25)

    # Generated at 441x441 (49 modules x 9 px) — kept pixel-exact for scanning.
    qr = Image.open(A / "apk-qr.png").convert("RGBA")

    cmd = [
        ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
        "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
        "-i", str(A / "voice-intro-ru.mp3"),
        "-i", str(A / "voice-features-ru.mp3"),
        "-i", str(A / "voice-cta-ru.mp3"),
        "-filter_complex",
        ("[1:a]adelay=1750|1750[a1];[2:a]adelay=5300|5300[a2];[3:a]adelay=12300|12300[a3];"
         "[a1][a2][a3]amix=inputs=3:duration=longest:normalize=0,volume=0.9[a]"),
        "-map", "0:v", "-map", "[a]",
        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "128k", "-t", str(DURATION), str(OUT / "apu-ad-15s.mp4"),
    ]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)

    for i in range(N):
        t = i / FPS
        z = 1.0 + 0.055 * (t / DURATION)
        cw, ch = int(bg_big.width / z), int(bg_big.height / z)
        l, top = (bg_big.width - cw) // 2, (bg_big.height - ch) // 2
        frame = bg_big.crop((l, top, l + cw, top + ch)).resize((W, H), Image.LANCZOS).convert("RGBA")

        if t < 2.5:
            for card, label, st, target, rot0 in zip(small_cards, labels, starts, targets, rots):
                if t < 1.35:
                    k = ease((t - st) / 0.45)
                    tx, ty = target
                    x = lerp(tx + (-70 if st == 0 else 70 if st == 0.36 else 0), tx, k)
                    y = lerp(ty + 85, ty, k)
                    sc, ang, a = lerp(0.86, 1, k), lerp(rot0 * 1.7, rot0, k), k
                else:
                    k = ease((t - 1.35) / 1.0)
                    tx, ty = target
                    x, y = lerp(tx, 960, k), lerp(ty, 390, k)
                    sc, ang, a = lerp(1, 0.26, k), lerp(rot0, 0, k), 1 - k
                if a <= 0:
                    continue
                im = card.rotate(ang, resample=Image.BICUBIC, expand=True)
                im = im.resize((max(1, int(im.width * sc)), max(1, int(im.height * sc))), Image.LANCZOS)
                im = fade(im, a)
                frame.alpha_composite(im, (int(x - im.width / 2), int(y - im.height / 2)))
                la = a * c01((t - st) / 0.35) * c01((1.55 - t) / 0.25)
                if la > 0:
                    d = ImageDraw.Draw(frame)
                    bb = d.textbbox((0, 0), label, font=f_label)
                    d.text((int(x - (bb[2] - bb[0]) / 2 - bb[0]), int(y - im.height / 2 - 50)),
                           label, font=f_label, fill=(*PAPER, int(235 * la)))

        if 1.35 <= t < 5.0:
            k = ease((t - 1.35) / 0.75)
            a = c01((t - 1.35) / 0.35) * c01((5.0 - t) / 0.5)
            gg = fade(g.resize((int(700 * lerp(0.45, 1, k)),) * 2, Image.LANCZOS), a)
            frame.alpha_composite(gg, (960 - gg.width // 2, 385 - gg.height // 2))
            ic = fade(icon.resize((int(330 * lerp(0.48, 1, k)),) * 2, Image.LANCZOS), a)
            frame.alpha_composite(ic, (960 - ic.width // 2, 385 - ic.height // 2))

        d = ImageDraw.Draw(frame)
        if 1.9 <= t < 5.0:
            out = c01((5.0 - t) / 0.35)
            centered(d, "APU", 585, f_apu, PAPER, int(255 * ease((t - 1.9) / 0.45) * out))
            centered(d, "мессенджер", 760, f_kind, MINT, int(255 * ease((t - 2.5) / 0.4) * out))
            centered(d, "Ближе друг к другу. Проще на связи.", 875, f_tag, PAPER,
                     int(255 * ease((t - 3.1) / 0.55) * out))
            lw = int(360 * ease((t - 3.55) / 0.6) * out)
            if lw > 0:
                d.rounded_rectangle((960 - lw // 2, 955, 960 + lw // 2, 959), radius=2,
                                    fill=(*GOLD, int(220 * out)))

        # Three feature screens, one after another.
        if 4.6 <= t < 10.7:
            for j, (title, body) in enumerate(feat):
                st = 5.0 + j * 1.8
                a = c01((t - st) / 0.35) * c01((st + 1.8 - t) / 0.35)
                if a <= 0:
                    continue
                k = ease((t - st) / 0.45)
                card = big_cards[j]
                x = int(560 - 55 * (1 - k))
                y = 550
                im = fade(card, a)
                frame.alpha_composite(im, (x - im.width // 2, y - im.height // 2))
                ta = int(255 * a)
                tx = 960
                d.text((tx, 360), title, font=f_title, fill=(*PAPER, ta))
                d.rounded_rectangle((tx, 445, tx + int(160 * k), 450), radius=3, fill=(*GOLD, ta))
                d.text((tx, 490), body, font=f_body, fill=(*MINT, ta))

        # QR end card with the direct APK link.
        if t >= 10.4:
            frame.alpha_composite(Image.new("RGBA", (W, H), (6, 18, 22, int(95 * c01((t - 10.4) / 0.4)))))
            a = ease((t - 10.4) / 0.5)
            d = ImageDraw.Draw(frame)
            centered(d, "Скачать APU", 165, f_cta, PAPER, int(255 * a))
            centered(d, "для Android", 270, f_sub, MINT, int(255 * a))
            card = Image.new("RGBA", (540, 540), (0, 0, 0, 0))
            cd = ImageDraw.Draw(card)
            cd.rounded_rectangle((0, 0, 539, 539), radius=36, fill=(*PAPER, int(250 * a)))
            cd.rounded_rectangle((2, 2, 537, 537), radius=35, outline=(*GOLD, int(255 * a)), width=5)
            card.alpha_composite(fade(qr, a), (50, 50))
            frame.alpha_composite(card, (690, 330))
            centered(d, "Наведите камеру — загрузка APK начнётся сразу", 905, f_hint, PAPER, int(255 * a))
            centered(d, APK_URL, 972, f_url, MINT, int(235 * a))

        rgb = frame.convert("RGB")
        if i == int(6.5 * FPS):
            rgb.save(OUT / "apu-ad-15s-feature.png")
        if i == int(13.8 * FPS):
            rgb.save(OUT / "apu-ad-15s-qr.png")
        proc.stdin.write(rgb.tobytes())

    proc.stdin.close()
    err = proc.stderr.read().decode(errors="replace")
    code = proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {err}")
    print(OUT / "apu-ad-15s.mp4")


if __name__ == "__main__":
    main()
