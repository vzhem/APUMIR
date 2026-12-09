#!/usr/bin/env python3
"""Render a simple, character-animated 9:16 APU TikTok clip with Pillow and FFmpeg."""
from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFont, ImageFilter
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
ASSET = OUT / "assets"
VOICE = OUT / "apu-tiktok-story-ru.mp3"
W, H, FPS, DURATION = 1080, 1920, 25, 22.0
FRAMES = int(FPS * DURATION)
NAVY = (8, 25, 57)
BLUE = (28, 91, 167)
GOLD = (244, 190, 77)
CREAM = (255, 246, 224)
TEAL = (102, 185, 179)
WHITE = (255, 255, 255)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(v):
    return max(0.0, min(1.0, v))


def ease(v):
    v = clamp(v)
    return v * v * (3 - 2 * v)


def font(px, bold=False):
    return ImageFont.truetype(BOLD if bold else FONT, px)


def gray(rgb):
    y = int(rgb[0] * .299 + rgb[1] * .587 + rgb[2] * .114)
    return (y, y, y)


def centered(draw, text, y, ft, color, cx=W // 2):
    b = draw.textbbox((0, 0), text, font=ft)
    draw.text((cx - (b[2] - b[0]) / 2 - b[0], y), text, font=ft, fill=color)


def rounded(draw, xy, radius, fill, outline=None, width=1):
    draw.rounded_rectangle(xy, radius=radius, fill=fill, outline=outline, width=width)


def draw_person(draw, cx, ground, hero, color_on, t, joy=0.0, scan=0.0):
    # Two intentionally simple circle-headed figures, matching the owner's requested style.
    if hero:
        head_x = cx + int(4 * math.sin(t * 2.1))
        head_y = ground - 780 + int(5 * math.sin(t * 2.3))
        body_color = NAVY if color_on else (52, 52, 52)
        trim = GOLD if color_on else (190, 190, 190)
        skin = (255, 229, 191) if color_on else (224, 224, 224)
        head_r = 143
        shoulder_y = ground - 510
    else:
        head_x = cx + int(7 * math.sin(t * 2.4 + .7))
        head_y = ground - 770 + int(8 * math.sin(t * 2.0 + .2))
        body_color = BLUE if color_on else (92, 92, 92)
        trim = TEAL if color_on else (180, 180, 180)
        skin = (255, 230, 198) if color_on else (224, 224, 224)
        head_r = 136
        shoulder_y = ground - 510 - int(35 * joy)

    # legs and shoes
    leg_y = ground - 180
    hip_x = cx
    leg_width = 48
    draw.line((hip_x - 48, ground - 300, hip_x - 78, leg_y), fill=body_color, width=leg_width)
    draw.line((hip_x + 48, ground - 300, hip_x + 75, leg_y), fill=body_color, width=leg_width)
    shoe = trim if color_on else (205, 205, 205)
    draw.ellipse((hip_x - 136, leg_y - 28, hip_x - 45, leg_y + 33), fill=shoe)
    draw.ellipse((hip_x + 42, leg_y - 28, hip_x + 134, leg_y + 33), fill=shoe)

    # torso and small APU badge
    torso = (cx - 128, ground - 570 - int(joy * 8), cx + 128, ground - 275)
    rounded(draw, torso, 84, body_color, outline=(22, 22, 22), width=7)
    if color_on:
        rounded(draw, (cx - 84, ground - 500, cx + 84, ground - 475), 12, trim)
        draw.ellipse((cx + 66, ground - 540, cx + 105, ground - 501), fill=GOLD,
                     outline=(24, 24, 24), width=4)

    # rear waving arm of hero, and friend lifting their free hand after the scan
    left_shoulder = (cx - 100, shoulder_y)
    if hero:
        wave = math.sin(t * 6.0) * 35 if t > 14.2 else 0
        hand = (cx + 230, ground - 715 + int(wave))
        elbow = (cx + 105, ground - 525 + int(wave * .25))
    else:
        raised = ease((t - 10.2) / 1.1) * joy
        hand = (cx - 245 - int(22 * math.sin(t * 5) * raised), ground - 685 + int(70 * (1 - raised)))
        elbow = (cx - 150, ground - 515 - int(50 * raised))
    draw.line((cx + 100, shoulder_y, elbow[0], elbow[1], hand[0], hand[1]),
              fill=body_color, width=55, joint="curve")
    draw.ellipse((hand[0] - 27, hand[1] - 27, hand[0] + 27, hand[1] + 27),
                 fill=skin, outline=(25, 25, 25), width=5)

    # Phone-holding arm points toward the other person. Its endpoint moves during scanning.
    if hero:
        phone_center = (cx - 175, ground - 580)
        elbow2 = (cx - 132, ground - 520)
        start = (cx - 97, shoulder_y + 22)
    else:
        approach = ease((t - 6.6) / 2.0) * (1 - ease((t - 11.1) / 1.0))
        phone_center = (cx + 125 + int(45 * approach), ground - 535 - int(75 * approach))
        elbow2 = (cx + 150, ground - 465 - int(25 * approach))
        start = (cx + 97, shoulder_y + 24)
    draw.line((start, elbow2, phone_center), fill=body_color, width=58, joint="curve")
    draw.ellipse((phone_center[0] - 28, phone_center[1] - 28,
                  phone_center[0] + 28, phone_center[1] + 28), fill=skin,
                 outline=(25, 25, 25), width=5)

    # round head, memorable curl, simple expressive face
    draw.ellipse((head_x - head_r, head_y - head_r, head_x + head_r, head_y + head_r),
                 fill=skin, outline=(22, 22, 22), width=8)
    if hero:
        draw.arc((head_x - 45, head_y - head_r - 22, head_x + 35, head_y - head_r + 64),
                 180, 500, fill=trim, width=18)
        draw.ellipse((head_x + 75, head_y + 74, head_x + 98, head_y + 96), fill=GOLD if color_on else (160, 160, 160))
    eye_y = head_y - 6
    eye_wink = joy > .86 and not hero
    draw.ellipse((head_x - 55, eye_y - 14, head_x - 35, eye_y + 15), fill=(25, 25, 25))
    if eye_wink:
        draw.arc((head_x + 26, eye_y - 12, head_x + 70, eye_y + 19), 180, 355,
                 fill=(25, 25, 25), width=7)
    else:
        draw.ellipse((head_x + 38, eye_y - 14, head_x + 58, eye_y + 15), fill=(25, 25, 25))
    smile = joy if not hero else max(.18, min(1, .45 + .45 * ease((t - 3.0) / 2.0)))
    mouth_y = head_y + 51
    if smile > .55:
        draw.arc((head_x - 45, mouth_y - 6, head_x + 48, mouth_y + 67), 5, 175,
                 fill=(48, 24, 24), width=9)
    else:
        draw.arc((head_x - 39, mouth_y + 12, head_x + 39, mouth_y + 56), 190, 350,
                 fill=(48, 24, 24), width=8)

    return phone_center


def draw_qr_phone(draw, center, qr_img, screen_tint, scale=1.0, show_qr=True):
    x, y = center
    pw, ph = int(108 * scale), int(180 * scale)
    x0, y0 = x - pw // 2, y - ph // 2
    rounded(draw, (x0, y0, x0 + pw, y0 + ph), 16, (18, 24, 35), outline=(10, 10, 10), width=5)
    rounded(draw, (x0 + 8, y0 + 11, x0 + pw - 8, y0 + ph - 11), 10, screen_tint)
    if show_qr:
        side = int(74 * scale)
        qr = qr_img.resize((side, side), Image.Resampling.NEAREST)
        # Center the QR inside the phone's pale screen.
        draw._image.paste(qr, (x - side // 2, y - side // 2), None)
    else:
        # A simple camera viewfinder makes it clear that the other person is scanning.
        c = (35, 48, 62)
        draw.rounded_rectangle((x-30, y-44, x+30, y+28), radius=8, outline=c, width=4)
        draw.line((x-18, y-25, x-5, y-25), fill=c, width=4)
        draw.line((x+18, y+7, x+5, y+7), fill=c, width=4)
        draw.line((x-31, y-4, x+31, y-4), fill=(231, 168, 64), width=4)
    return (x0, y0, x0 + pw, y0 + ph)


def main():
    qr = Image.open(ASSET / "apk-qr.png").convert("RGB")
    f_hook = font(62, True)
    f_brand = font(72, True)
    f_sub = font(39)
    f_label = font(35, True)
    f_end = font(56, True)
    f_url = font(27)

    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-i", str(VOICE), "-af", "loudnorm=I=-16:LRA=11:TP=-1",
           "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-movflags", "+faststart",
           "-t", str(DURATION), str(OUT / "apu-tiktok-animated-22s.mp4")]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    ground = 1510

    for i in range(FRAMES):
        t = i / FPS
        # Compose a colored cartoon scene, then reveal it over its grayscale twin with a moving wipe.
        color_scene = Image.new("RGB", (W, H), (11, 26, 56))
        d = ImageDraw.Draw(color_scene)
        # Soft twilight background and ground horizon.
        for yy in range(0, H, 8):
            p = yy / H
            c = (int(13 + 18*p), int(29 + 25*p), int(64 + 20*p))
            d.rectangle((0, yy, W, yy + 8), fill=c)
        # Distant skyline silhouettes with a few warm windows.
        for j, (x, bw, bh) in enumerate([(45, 120, 240), (175, 100, 330), (875, 155, 280), (920, 110, 390)]):
            top = ground - 480 - bh
            d.rectangle((x, top, x+bw, ground-480), fill=(23, 50, 91))
            for wx in range(x+22, x+bw-15, 38):
                for wy in range(top+32, ground-500, 58):
                    d.rectangle((wx, wy, wx+12, wy+20), fill=(178, 148, 85))
        d.ellipse((902, 432, 972, 502), fill=(239, 198, 116))
        # Park bench and ground.
        d.rectangle((0, ground, W, H), fill=(15, 43, 82))
        d.line((0, ground, W, ground), fill=(231, 198, 132), width=8)
        d.rounded_rectangle((205, 1220, 875, 1280), radius=20, fill=(70, 103, 129), outline=(10, 23, 45), width=7)
        d.line((280, 1275, 255, 1490), fill=(18, 35, 58), width=20)
        d.line((800, 1275, 830, 1490), fill=(18, 35, 58), width=20)
        # Floating lights add life and a sense of the color pulse.
        for k in range(16):
            x = (k * 173 + int(t * (24 + k % 4))) % W
            y = 320 + (k * 139) % 730
            r = 5 + (k % 3) * 2
            d.ellipse((x-r, y-r, x+r, y+r), fill=(251, 211, 125))

        joy = ease((t - 9.0) / 2.0)
        if t > 10.4:
            joy = 1.0
        friend_center = 300 + int(38 * ease((t - 8.6) / 1.5))
        hero_phone = draw_person(d, 755, ground, True, True, t, joy=1.0)
        friend_phone = draw_person(d, friend_center, ground, False, True, t, joy=joy)
        hero_phone_box = draw_qr_phone(d, hero_phone, qr, (255, 251, 237), 1.0)
        friend_phone_box = draw_qr_phone(d, friend_phone, qr, (246, 250, 255), .93, show_qr=False)

        # Gold wave graphic begins at the hero's phone and sweeps left as APU is opened.
        color_start, color_end = 2.7, 9.8
        if t < color_start:
            boundary = W + 200
        elif t < 4.3:
            boundary = 1280 - 700 * ease((t - color_start) / (4.3 - color_start))
        elif t < color_end:
            boundary = 580 - 490 * ease((t - 4.3) / (color_end - 4.3))
        else:
            boundary = -200
        maskrow = Image.new("L", (W, 1))
        maskrow.putdata([int(255 * clamp((x - (boundary - 28)) / 56)) for x in range(W)])
        mask = maskrow.resize((W, H), Image.Resampling.NEAREST)
        mono = Image.new("RGB", (W, H), (0, 0, 0))
        import PIL.ImageOps
        gray_scene = PIL.ImageOps.grayscale(color_scene).convert("RGB")
        frame = Image.composite(color_scene, gray_scene, mask).convert("RGBA")

        # A traveling gold edge is the visible color wave.
        if color_start <= t <= color_end:
            edge_x = int(boundary)
            if -30 < edge_x < W + 30:
                glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
                gd = ImageDraw.Draw(glow)
                gd.line((edge_x, 470, edge_x, 1370), fill=(255, 210, 105, 150), width=16)
                gd.ellipse((edge_x-70, 880, edge_x+70, 1020), fill=(255, 223, 139, 85))
                frame.alpha_composite(glow.filter(ImageFilter.GaussianBlur(24)))
                ImageDraw.Draw(frame).line((edge_x, 490, edge_x, 1360), fill=(255, 228, 159, 210), width=5)

        d = ImageDraw.Draw(frame)
        # Hero holds the QR out. A pulsing bracket draws attention to the phone as the scan begins.
        if 5.0 <= t <= 11.2:
            pulse = .5 + .5 * math.sin(t * 8)
            x0, y0, x1, y1 = hero_phone_box
            pad = 16 + int(7 * pulse)
            d.rounded_rectangle((x0-pad, y0-pad, x1+pad, y1+pad), radius=24,
                                outline=(255, 207, 107, int(140 + 110*pulse)), width=5)
        # The friend's camera beam travels to the hero's phone; the beam pulses as they scan.
        if 7.4 <= t <= 10.8:
            p = ease((t - 7.4) / 3.4)
            x0 = friend_phone[0] + 45
            y0 = friend_phone[1] - 30
            x1 = hero_phone[0] - 28
            y1 = hero_phone[1] + 6
            ex, ey = x0 + (x1-x0)*p, y0 + (y1-y0)*p
            d.line((x0, y0, ex, ey), fill=(255, 228, 155, 220), width=7)
            d.ellipse((ex-18, ey-18, ex+18, ey+18), fill=(255, 251, 221, 245), outline=GOLD, width=5)

        # Short opening copy in a safe upper area.
        if t < 2.5:
            centered(d, "ДАВНО НЕ ОБЩАЛИСЬ?", 225, f_hook, CREAM)
        elif 2.5 <= t < 5.8:
            a = int(255 * (1 - ease((t - 5.1) / .7)))
            centered(d, "APU", 200, f_brand, (*GOLD, a))
            centered(d, "И СНОВА НА СВЯЗИ", 295, f_sub, (*CREAM, a))
        if 10.7 <= t < 15.4:
            a = int(255 * (1 - ease((t - 14.8) / .6)))
            # Message bubbles pop in with a small bounce as the friend becomes colorful and happy.
            if t >= 11.0:
                b1 = ease((t - 11.0) / .35)
                x, y = 170, 535 - int(14 * math.sin(min(1, (t-11)*3) * math.pi))
                d.rounded_rectangle((x, y, x+250, y+82), radius=34,
                                    fill=(255, 249, 230, int(245*b1)), outline=GOLD, width=4)
                centered(d, "Привет!", y+20, f_label, NAVY, cx=x+125)
            if t >= 12.7:
                b2 = ease((t - 12.7) / .35)
                x, y = 655, 535 - int(14 * math.sin(min(1, (t-12.7)*3) * math.pi))
                d.rounded_rectangle((x, y, x+300, y+82), radius=34,
                                    fill=(255, 249, 230, int(245*b2)), outline=GOLD, width=4)
                centered(d, "Я на связи!", y+20, f_label, NAVY, cx=x+150)
            if t < 12.8:
                centered(d, "СКАНИРУЙ — И ПИШИ ДРУГУ", 255, f_sub, (*CREAM, a))
            else:
                centered(d, "СНОВА БЛИЖЕ, ДАЖЕ НА РАССТОЯНИИ", 255, f_sub, (*CREAM, a))

        # Final QR screen overlays the animation with a gentle fade/scale; it remains long enough to scan.
        if t >= 16.3:
            q = ease((t - 16.3) / .75)
            veil = Image.new("RGBA", (W, H), (4, 14, 36, int(205 * q)))
            frame.alpha_composite(veil)
            d = ImageDraw.Draw(frame)
            a = int(255 * q)
            centered(d, "СКАЧАТЬ APU", 250, f_brand, (*CREAM, a))
            centered(d, "и продолжить общение", 340, f_sub, (*TEAL, a))
            # Real QR card, scaled from its crisp source without blur/interpolation.
            side = int(650 * (.90 + .10*q))
            code = qr.resize((side-100, side-100), Image.Resampling.NEAREST)
            card = Image.new("RGBA", (side, side), (255, 251, 236, int(255*q)))
            cd = ImageDraw.Draw(card)
            cd.rounded_rectangle((0, 0, side-1, side-1), radius=34,
                                 outline=(*GOLD, int(255*q)), width=7)
            card.alpha_composite(code.convert("RGBA"), ((side-code.width)//2, (side-code.height)//2))
            frame.alpha_composite(card, (W//2-side//2, 495 + int(22*(1-q))))
            d = ImageDraw.Draw(frame)
            centered(d, "СДЕЛАЙТЕ СКРИНШОТ QR-КОДА", 1195, f_label, (*GOLD, a))
            centered(d, "чтобы сохранить ссылку", 1250, f_sub, (*CREAM, a))
            centered(d, "apu.clan.su/downloads/app-release.apk", 1340, f_url, (*TEAL, a))

        if i == 12:
            frame.convert("RGB").save(OUT / "apu-tiktok-animated-cover.jpg", quality=92)
        elif i == int(19.2 * FPS):
            frame.convert("RGB").save(OUT / "apu-tiktok-animated-qr-preview.jpg", quality=94)
        proc.stdin.write(frame.convert("RGB").tobytes())

    proc.stdin.close()
    stderr = proc.stderr.read().decode(errors="replace")
    code = proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {stderr}")
    print(OUT / "apu-tiktok-animated-22s.mp4")


if __name__ == "__main__":
    main()
