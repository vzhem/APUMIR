#!/usr/bin/env python3
"""Render the first 5 seconds of the APU YouTube ad (draft)."""

from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
OUT_DIR = ROOT / "design" / "video"
ASSETS = OUT_DIR / "assets"
W, H = 1920, 1080
FPS = 30
DURATION = 5.0
FRAMES = int(FPS * DURATION)

FONT_REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
FONT_BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

GOLD = (244, 198, 79)
MINT = (188, 233, 219)
PAPER = (246, 251, 248)


def clamp01(x: float) -> float:
    return max(0.0, min(1.0, x))


def ease(x: float) -> float:
    x = clamp01(x)
    return 1 - (1 - x) ** 3


def lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


def with_alpha(img: Image.Image, alpha: float) -> Image.Image:
    if alpha >= 0.999:
        return img
    out = img.copy()
    a = out.getchannel("A").point(lambda p: int(p * alpha))
    out.putalpha(a)
    return out


def rounded_card(path: Path) -> Image.Image:
    src = Image.open(path).convert("RGB")
    target_ratio = 240 / 534
    w, h = src.size
    if w / h > target_ratio:
        new_w = int(h * target_ratio)
        src = src.crop(((w - new_w) // 2, 0, (w + new_w) // 2, h))
    else:
        new_h = int(w / target_ratio)
        src = src.crop((0, (h - new_h) // 2, w, (h + new_h) // 2))
    card = src.resize((240, 534), Image.LANCZOS).convert("RGBA")
    mask = Image.new("L", (240, 534), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 239, 533), radius=26, fill=255)
    card.putalpha(mask)
    border = Image.new("RGBA", (240, 534), (0, 0, 0, 0))
    ImageDraw.Draw(border).rounded_rectangle(
        (1, 1, 238, 532), radius=25, outline=(*GOLD, 130), width=2
    )
    card.alpha_composite(border)
    return card


def radial_glow(size: int) -> Image.Image:
    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(glow)
    pad = int(size * 0.18)
    d.ellipse((pad, pad, size - pad, size - pad), fill=(*GOLD, 105))
    return glow.filter(ImageFilter.GaussianBlur(int(size * 0.10)))


def draw_centered(draw: ImageDraw.ImageDraw, text: str, y: int, font: ImageFont.FreeTypeFont,
                  color: tuple, alpha: int) -> None:
    if alpha <= 0:
        return
    bbox = draw.textbbox((0, 0), text, font=font)
    tw = bbox[2] - bbox[0]
    draw.text(((W - tw) // 2 - bbox[0], y), text, font=font, fill=(*color, alpha))


def main() -> None:
    ffmpeg = subprocess.check_output(
        ["bash", "-lc",
         f"{ROOT}/.venv/bin/python -c 'import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())'"],
        text=True,
    ).strip()

    bg = Image.open(ASSETS / "hero-mesh-bg.png").convert("RGB")
    bg_big = bg.resize((int(W * 1.10), int(H * 1.10)), Image.LANCZOS)

    icon = Image.open(ROOT / "design/app-icon/apu-final-icon-mesh.png").convert("RGBA")
    icon = icon.resize((330, 330), Image.LANCZOS)
    icon_mask = Image.new("L", icon.size, 0)
    ImageDraw.Draw(icon_mask).rounded_rectangle((0, 0, 329, 329), radius=74, fill=255)
    icon_mask = icon_mask.filter(ImageFilter.GaussianBlur(7))
    icon.putalpha(icon_mask)

    glow = radial_glow(700)
    cards = [
        rounded_card(ROOT / "release-upload/store/screenshots/direct-chat.png"),
        rounded_card(ROOT / "release-upload/store/screenshots/group-topics.png"),
        rounded_card(ROOT / "release-upload/store/screenshots/chat-list.png"),
    ]
    labels = ["Личные чаты", "Сообщества", "Файлы"]
    starts = [0.0, 0.18, 0.36]
    targets = [(430, 585), (960, 555), (1490, 585)]
    rotations = [-8, 0, 8]

    font_label = ImageFont.truetype(FONT_REG, 27)
    font_apu = ImageFont.truetype(FONT_BOLD, 152)
    font_kind = ImageFont.truetype(FONT_REG, 37)
    font_tag = ImageFont.truetype(FONT_REG, 45)

    frames_dir = OUT_DIR / "frames"
    frames_dir.mkdir(parents=True, exist_ok=True)
    for old in frames_dir.glob("frame_*.png"):
        old.unlink()

    for i in range(FRAMES):
        t = i / FPS
        # Slow push-in on the mesh background.
        z = 1.0 + 0.045 * (t / DURATION)
        cw, ch = int(bg_big.width / z), int(bg_big.height / z)
        left = (bg_big.width - cw) // 2
        top = (bg_big.height - ch) // 2
        frame = bg_big.crop((left, top, left + cw, top + ch)).resize((W, H), Image.LANCZOS).convert("RGBA")
        frame.alpha_composite(Image.new("RGBA", (W, H), (7, 21, 25, 55)))

        # Three real app screens converge into one.
        for idx, (card, label, start, target, rot0) in enumerate(
            zip(cards, labels, starts, targets, rotations)
        ):
            if t < 2.45:
                if t < 1.35:
                    k = ease((t - start) / 0.45)
                    tx, ty = target
                    x = lerp(tx + (-70 if idx == 0 else 70 if idx == 2 else 0), tx, k)
                    y = lerp(ty + 85, ty, k)
                    scale = lerp(0.86, 1.0, k)
                    angle = lerp(rot0 * 1.7, rot0, k)
                    alpha = lerp(0.0, 1.0, k)
                else:
                    k = ease((t - 1.35) / 1.0)
                    tx, ty = target
                    x = lerp(tx, 960, k)
                    y = lerp(ty, 390, k)
                    scale = lerp(1.0, 0.26, k)
                    angle = lerp(rot0, 0.0, k)
                    alpha = 1.0 - k
                if alpha <= 0:
                    continue
                c = card.rotate(angle, resample=Image.BICUBIC, expand=True)
                c = c.resize((max(1, int(c.width * scale)), max(1, int(c.height * scale))), Image.LANCZOS)
                c = with_alpha(c, alpha)
                frame.alpha_composite(c, (int(x - c.width / 2), int(y - c.height / 2)))
                if t < 1.55:
                    la = alpha * clamp01((t - start) / 0.35) * clamp01((1.55 - t) / 0.25)
                    if la > 0:
                        d = ImageDraw.Draw(frame)
                        bb = d.textbbox((0, 0), label, font=font_label)
                        lw = bb[2] - bb[0]
                        d.text((int(x - lw / 2 - bb[0]), int(y - c.height / 2 - 50)), label,
                               font=font_label, fill=(*PAPER, int(235 * la)))

        # Logo reveal.
        if t >= 1.35:
            k = ease((t - 1.35) / 0.75)
            fade = clamp01((t - 1.35) / 0.35)
            gs = int(700 * lerp(0.45, 1.0, k))
            g = glow.resize((gs, gs), Image.LANCZOS)
            g = with_alpha(g, fade)
            frame.alpha_composite(g, (960 - gs // 2, 385 - gs // 2))
            ic_s = int(330 * lerp(0.48, 1.0, k))
            ic = icon.resize((ic_s, ic_s), Image.LANCZOS)
            ic = with_alpha(ic, fade)
            frame.alpha_composite(ic, (960 - ic_s // 2, 385 - ic_s // 2))

        d = ImageDraw.Draw(frame)
        draw_centered(d, "APU", 585, font_apu, PAPER, int(255 * ease((t - 1.95) / 0.45)))
        draw_centered(d, "мессенджер", 760, font_kind, MINT, int(255 * ease((t - 2.5) / 0.4)))
        tag_a = int(255 * ease((t - 3.1) / 0.55))
        draw_centered(d, "Ближе друг к другу. Проще на связи.", 875, font_tag, PAPER, tag_a)
        line_a = int(220 * ease((t - 3.55) / 0.5))
        if line_a > 0:
            lw = int(360 * ease((t - 3.55) / 0.6))
            d.rounded_rectangle((960 - lw // 2, 955, 960 + lw // 2, 959), radius=2,
                                fill=(*GOLD, line_a))

        frame.convert("RGB").save(frames_dir / f"frame_{i:04d}.png")

    out = OUT_DIR / "apu-intro-5s.mp4"
    cmd = [
        ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
        "-framerate", str(FPS), "-i", str(frames_dir / "frame_%04d.png"),
        "-i", str(ASSETS / "voice-intro-ru.mp3"),
        "-filter_complex",
        "[1:a]adelay=1750|1750,afade=t=in:st=1.75:d=0.12,afade=t=out:st=4.35:d=0.55[a]",
        "-map", "0:v", "-map", "[a]",
        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "128k", "-t", str(DURATION), str(out),
    ]
    subprocess.run(cmd, check=True)
    # A still frame for quick review.
    (OUT_DIR / "apu-intro-5s-poster.png").write_bytes(
        (frames_dir / "frame_0120.png").read_bytes()
    )
    print(out)


if __name__ == "__main__":
    main()
