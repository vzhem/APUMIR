#!/usr/bin/env python3
"""Render episode 2: simple APU character animation about photo/video stories."""
from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFont, ImageOps, ImageFilter
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
ASSET = OUT / "assets"
VOICE = OUT / "apu-tiktok-episode2-stories-ru.mp3"
W, H, FPS, DURATION = 1080, 1920, 25, 24.0
FRAMES = FPS * DURATION
NAVY = (8, 25, 57)
BLUE = (30, 91, 164)
GOLD = (244, 190, 77)
CREAM = (255, 246, 224)
TEAL = (91, 179, 173)
DARK = (22, 26, 34)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(v):
    return max(0.0, min(1.0, v))


def ease(v):
    v = clamp(v)
    return v * v * (3 - 2 * v)


def ft(px, bold=False):
    return ImageFont.truetype(BOLD if bold else FONT, px)


def gray(rgb):
    y = int(.299*rgb[0] + .587*rgb[1] + .114*rgb[2])
    return (y, y, y)


def centered(draw, text, y, font, color, cx=W//2):
    b = draw.textbbox((0, 0), text, font=font)
    draw.text((cx - (b[2]-b[0])/2 - b[0], y), text, font=font, fill=color)


def rounded(draw, xy, radius, fill, outline=(20, 20, 20), width=6):
    draw.rounded_rectangle(xy, radius=radius, fill=fill, outline=outline, width=width)


def draw_character(draw, cx, ground, hero, t, joy, phone_y):
    # Reusable circle-head hero/friend design from episode 1, now animated with pose changes.
    bob = 5 * math.sin(t * (2.2 if hero else 2.5) + (0 if hero else .7))
    hx = int(cx + 3 * math.sin(t*1.8))
    hy = int(ground - 780 + bob - (10*joy if not hero else 0))
    body = NAVY if hero else BLUE
    accent = GOLD if hero else TEAL
    skin = (255, 229, 193)
    head_r = 142 if hero else 136
    shoulder = ground - 515
    # legs, feet, torso
    draw.line((cx-45, ground-300, cx-76, ground-174), fill=body, width=48)
    draw.line((cx+45, ground-300, cx+74, ground-174), fill=body, width=48)
    draw.ellipse((cx-133, ground-207, cx-43, ground-147), fill=accent, outline=DARK, width=5)
    draw.ellipse((cx+42, ground-207, cx+132, ground-147), fill=accent, outline=DARK, width=5)
    rounded(draw, (cx-127, ground-575, cx+127, ground-276), 82, body, DARK, 7)
    draw.rounded_rectangle((cx-84, ground-500, cx+84, ground-477), radius=10, fill=accent)
    if hero:
        draw.ellipse((cx+65, ground-545, cx+105, ground-505), fill=GOLD, outline=DARK, width=4)
    # back arm: hero waves after publishing; friend raises a hand after viewing.
    if hero:
        wave = int(44*math.sin(t*6.0)) if t > 13.0 else 0
        elbow = (cx+152, shoulder-65+wave//3)
        hand = (cx+224, shoulder-200+wave)
    else:
        raise_k = ease((t-10.0)/1.0) * joy
        elbow = (cx-152, shoulder-65-int(45*raise_k))
        hand = (cx-223, shoulder-150-int(110*raise_k)+int(28*math.sin(t*5)*raise_k))
    draw.line((cx+(96 if hero else -96), shoulder, elbow[0], elbow[1], hand[0], hand[1]),
              fill=body, width=54, joint="curve")
    draw.ellipse((hand[0]-26, hand[1]-26, hand[0]+26, hand[1]+26), fill=skin, outline=DARK, width=5)
    # phone arm reaches toward the other person; height rises into a recording pose.
    if hero:
        phone = (565, int(phone_y))
        elbow2 = (cx-136, shoulder-65)
        start = (cx-97, shoulder+18)
    else:
        lift = ease((t-8.0)/1.5)
        phone = (436 + int(18*lift), int(phone_y))
        elbow2 = (cx+145, shoulder-45-int(50*lift))
        start = (cx+96, shoulder+18)
    draw.line((start, elbow2, phone), fill=body, width=56, joint="curve")
    draw.ellipse((phone[0]-27, phone[1]-27, phone[0]+27, phone[1]+27), fill=skin, outline=DARK, width=5)
    # face with a small distinctive curl on the recurring hero
    draw.ellipse((hx-head_r, hy-head_r, hx+head_r, hy+head_r), fill=skin, outline=DARK, width=8)
    if hero:
        draw.arc((hx-42, hy-head_r-22, hx+45, hy-head_r+60), 180, 500, fill=GOLD, width=18)
    eye_y = hy-3
    draw.ellipse((hx-55, eye_y-12, hx-35, eye_y+15), fill=DARK)
    if joy > .85 and not hero:
        draw.arc((hx+28, eye_y-10, hx+72, eye_y+18), 180, 355, fill=DARK, width=7)
    else:
        draw.ellipse((hx+38, eye_y-12, hx+58, eye_y+15), fill=DARK)
    smile = max(.15, joy) if not hero else .65
    if smile > .55:
        draw.arc((hx-44, hy+42, hx+45, hy+108), 5, 175, fill=(55, 27, 25), width=9)
    else:
        draw.arc((hx-38, hy+61, hx+38, hy+105), 190, 350, fill=(55, 27, 25), width=8)
    return phone


def draw_phone(draw, center, mode, t, qr_source=None):
    x, y = center
    pw, ph = 106, 178
    rounded(draw, (x-pw//2, y-ph//2, x+pw//2, y+ph//2), 19, (20, 25, 34), DARK, 5)
    rounded(draw, (x-pw//2+8, y-ph//2+10, x+pw//2-8, y+ph//2-10), 12, (249, 249, 246), DARK, 2)
    sx0, sy0, sx1, sy1 = x-42, y-65, x+42, y+25
    if mode == "camera":
        # Tiny animated sunset preview with framing corners and a blinking REC indicator.
        draw.rectangle((sx0, sy0, sx1, sy1), fill=(71, 130, 171))
        draw.ellipse((x+12, sy0+10, x+34, sy0+32), fill=(246, 183, 75))
        draw.polygon([(sx0, sy1), (sx0+26, sy0+36), (x, sy1), (x+26, sy0+28), (sx1, sy1)], fill=(38, 82, 112))
        draw.rectangle((sx0, sy1-4, sx1, sy1+6), fill=(20, 44, 69))
        draw.ellipse((x-6, sy0+10, x+6, sy0+22), fill=GOLD)
        draw.ellipse((x-18, sy1+8, x+18, sy1+44), fill=(249, 249, 244), outline=GOLD, width=4)
    elif mode == "preview":
        # Story preview with a gold ring and a clear posting action.
        draw.ellipse((x-26, sy0-4, x+26, sy0+48), fill=(255, 226, 180), outline=GOLD, width=5)
        draw.rectangle((sx0, sy0+55, sx1, sy1+12), fill=(63, 120, 160))
        draw.ellipse((x+14, sy0+58, x+30, sy0+74), fill=(246, 183, 75))
        draw.polygon([(sx0, sy1+12), (x-12, sy0+68), (x+4, sy1+12), (x+23, sy0+70), (sx1, sy1+12)], fill=(36, 75, 99))
        draw.ellipse((x-9, sy1+20, x+9, sy1+38), fill=GOLD)
    else:  # viewing a friend's story
        draw.rectangle((sx0, sy0, sx1, sy1+20), fill=(63, 120, 160))
        draw.ellipse((x+12, sy0+8, x+33, sy0+29), fill=(246, 183, 75))
        draw.polygon([(sx0, sy1+20), (x-20, sy0+35), (x, sy1+20), (x+21, sy0+28), (sx1, sy1+20)], fill=(36, 75, 99))
        draw.arc((x-35, y+45, x+35, y+102), 180, 355, fill=GOLD, width=5)
        draw.ellipse((x-8, y+79, x+8, y+95), fill=(218, 86, 91))
    # top speaker
    draw.rounded_rectangle((x-14, y-ph//2+5, x+14, y-ph//2+10), radius=3, fill=(110, 110, 110))


def draw_heart(draw, x, y, size, color):
    s = size
    draw.ellipse((x-s, y-s, x, y), fill=color)
    draw.ellipse((x, y-s, x+s, y), fill=color)
    draw.polygon([(x-s, y-s//3), (x+s, y-s//3), (x, y+s)], fill=color)


def build_scene(t, qr_source):
    scene = Image.new("RGB", (W, H), NAVY)
    d = ImageDraw.Draw(scene)
    # Simple evening park backdrop with a clean sky and a sunset that brightens with the story.
    for y in range(0, H, 8):
        p = y/H
        c = (int(21-5*p), int(59-22*p), int(96-25*p))
        d.rectangle((0, y, W, y+8), fill=c)
    ground = 1510
    # Distant buildings and windows
    for x, w, h in [(28, 130, 260), (165, 110, 345), (820, 118, 270), (944, 125, 355)]:
        top = ground-470-h
        d.rectangle((x, top, x+w, ground-470), fill=(22, 49, 82))
        for wx in range(x+20, x+w-12, 34):
            for wy in range(top+30, ground-490, 50):
                d.rectangle((wx, wy, wx+10, wy+18), fill=(221, 181, 99))
    # Sunset peeks from behind the skyline, the same moment hero records.
    sun_y = 475 + int(10*math.sin(t*.7))
    d.ellipse((822, sun_y-58, 938, sun_y+58), fill=(246, 187, 88))
    # Bench, pavement and simple plants
    d.rectangle((0, ground, W, H), fill=(17, 43, 68))
    d.line((0, ground, W, ground), fill=(223, 188, 123), width=7)
    d.rounded_rectangle((190, 1214, 890, 1275), radius=19, fill=(76, 108, 126), outline=(18, 31, 45), width=7)
    d.line((272, 1268, 250, 1490), fill=(17, 34, 52), width=18)
    d.line((820, 1268, 844, 1490), fill=(17, 34, 52), width=18)
    # Small decorative sparkles become noticeable when recording.
    for k in range(12):
        x = (65 + k*91 + int(t*(10+k%3))) % W
        y = 420 + (k*97) % 300
        r = 4 + k%3
        d.ellipse((x-r, y-r, x+r, y+r), fill=(248, 220, 160))

    joy = ease((t-9.2)/1.5)
    hero_phone_y = int(1015 - 170*ease((t-2.1)/1.7))
    if t > 6.3:
        hero_phone_y = int(845 + 6*math.sin(t*3))
    friend_phone_y = int(1035 - 170*ease((t-8.0)/1.5))
    hero_phone = draw_character(d, 755, ground, True, t, joy=1.0, phone_y=hero_phone_y)
    friend_phone = draw_character(d, 310, ground, False, t, joy=joy, phone_y=friend_phone_y)
    mode_hero = "camera" if t < 4.8 else "preview"
    mode_friend = "camera" if t < 9.0 else "view"
    draw_phone(d, hero_phone, mode_hero, t, qr_source)
    draw_phone(d, friend_phone, mode_friend, t, qr_source)

    # A gold story ring appears around the hero once the moment is posted.
    if 5.2 <= t < 10.0:
        p = ease((t-5.2)/.45)
        ring_r = 167 + int(7*math.sin(t*5))
        d.arc((755-ring_r, 730-ring_r, 755+ring_r, 730+ring_r),
              int((t*130)%360), int((t*130)%360)+300,
              fill=(255, 205, 91, int(240*p)), width=10)
        d.arc((755-ring_r-11, 730-ring_r-11, 755+ring_r+11, 730+ring_r+11),
              int((t*130+180)%360), int((t*130+180)%360)+95,
              fill=(255, 244, 214, int(210*p)), width=4)
    return scene, hero_phone, friend_phone


def main():
    qr = Image.open(ASSET / "apk-qr.png").convert("RGB")
    f_hook = ft(57, True)
    f_title = ft(63, True)
    f_body = ft(37)
    f_bubble = ft(31, True)
    f_brand = ft(76, True)
    f_qr = ft(38, True)
    f_url = ft(25)
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
           "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-i", str(VOICE), "-af", "loudnorm=I=-16:LRA=11:TP=-1",
           "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-movflags", "+faststart",
           "-t", str(DURATION), str(OUT / "apu-tiktok-episode2-stories-24s.mp4")]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)

    for i in range(int(FRAMES)):
        t = i/FPS
        color_scene, hero_phone, friend_phone = build_scene(t, qr)
        bw_scene = ImageOps.grayscale(color_scene).convert("RGB")
        # The reveal starts at the recording phone and sweeps across the world to the viewer.
        if t < 2.65:
            boundary = W + 160
        elif t < 3.75:
            boundary = (W + 160) - ((W + 160) - 610)*ease((t-2.65)/(3.75-2.65))
        elif t < 9.5:
            boundary = 610 - 470*ease((t-3.75)/(9.5-3.75))
        else:
            boundary = -140
        row = Image.new("L", (W, 1))
        row.putdata([int(255*clamp((x-(boundary-30))/60)) for x in range(W)])
        mask = row.resize((W, H), Image.Resampling.NEAREST)
        frame = Image.composite(color_scene, bw_scene, mask).convert("RGBA")
        d = ImageDraw.Draw(frame)

        # Moving color front plus a quick phone flash make the change feel caused by posting the story.
        if 2.65 <= t < 9.5 and 0 < boundary < W:
            edge = int(boundary)
            d.line((edge, 455, edge, 1385), fill=(255, 224, 154, 220), width=5)
            if 4.35 <= t <= 5.0:
                pulse = 1-abs(t-4.68)/.32
                r = int(75+55*pulse)
                glow = Image.new("RGBA", (W,H), (0,0,0,0))
                gd = ImageDraw.Draw(glow)
                gd.ellipse((hero_phone[0]-r, hero_phone[1]-r, hero_phone[0]+r, hero_phone[1]+r),
                           fill=(255, 213, 125, int(80*pulse)))
                frame.alpha_composite(glow.filter(ImageFilter.GaussianBlur(18)))
                d = ImageDraw.Draw(frame)

        # Camera framing marks and REC blink while the hero records the sunset.
        if 2.2 <= t < 5.2:
            x, y = hero_phone
            p = 0.6 + .4*math.sin(t*10)
            d.ellipse((x-49, y-82, x-37, y-70), fill=(224, 65, 70, int(255*p)))
            # Four animated viewfinder corners
            for sx, sy in [(-61,-96),(61,-96),(-61,96),(61,96)]:
                xx, yy = x+sx, y+sy
                d.line((xx, yy, xx-math.copysign(22,sx), yy), fill=CREAM, width=5)
                d.line((xx, yy, xx, yy-math.copysign(22,sy)), fill=CREAM, width=5)
        if 4.55 <= t < 4.85:
            # Shutter flash and star burst
            p = 1-abs(t-4.7)/.15
            d.ellipse((hero_phone[0]-150, hero_phone[1]-170, hero_phone[0]+150, hero_phone[1]+170),
                      fill=(255, 255, 255, int(110*p)))
            for ang in range(0,360,45):
                rad = math.radians(ang)
                x0,y0=hero_phone[0]+math.cos(rad)*80,hero_phone[1]+math.sin(rad)*80
                x1,y1=hero_phone[0]+math.cos(rad)*150,hero_phone[1]+math.sin(rad)*150
                d.line((x0,y0,x1,y1),fill=(255,238,190,int(230*p)),width=7)

        # The recipient's phone lights up with a story ring and the friend taps a reaction.
        if 8.7 <= t < 12.0:
            x,y=friend_phone
            r=65+int(10*math.sin(t*6))
            d.ellipse((x-r,y-r,x+r,y+r),outline=(255,204,94,230),width=7)
        if 11.0 <= t < 15.5:
            p=ease((t-11.0)/.45)
            heart_x=friend_phone[0]+int(185*p)
            heart_y=friend_phone[1]-int(155*p)+int(22*math.sin(t*7))
            sz=31+int(12*math.sin(t*5)**2)
            d.ellipse((heart_x-sz,heart_y-sz,heart_x,heart_y),fill=(228,79,104,255))
            d.ellipse((heart_x,heart_y-sz,heart_x+sz,heart_y),fill=(228,79,104,255))
            d.polygon([(heart_x-sz,heart_y-sz//3),(heart_x+sz,heart_y-sz//3),(heart_x,heart_y+sz)],fill=(228,79,104,255))

        # Copy appears in the upper safe zone, while the same continuous scene keeps moving below.
        if t < 2.5:
            c=CREAM if t<2.65 else gray(CREAM)
            centered(d,"ПОКАЖИ ДРУГУ СВОЙ ДЕНЬ",220,f_hook,c)
        elif 2.5 <= t < 6.6:
            centered(d,"ФОТО В ИСТОРИИ APU",210,f_title,GOLD)
            centered(d,"подпись — и друзья увидят момент",300,f_body,CREAM)
        elif 6.6 <= t < 10.8:
            centered(d,"ОПУБЛИКУЙ — И ДРУГ УВИДИТ",220,f_hook,CREAM)
        elif 10.8 <= t < 16.0:
            centered(d,"СМОТРИ И РЕАГИРУЙ",210,f_hook,CREAM)
            centered(d,"и оставляй комментарий",280,f_body,CREAM)
        if 11.6 <= t < 15.8:
            p=ease((t-11.6)/.4)
            x,y=185,495
            d.rounded_rectangle((x,y,x+265,y+78),radius=34,fill=(255,249,232,int(245*p)),outline=GOLD,width=4)
            centered(d,"Красивое фото!",y+20,f_bubble,NAVY,cx=x+132)
            if t>13.1:
                p2=ease((t-13.1)/.4)
                x2,y2=638,495
                d.rounded_rectangle((x2,y2,x2+250,y2+78),radius=34,fill=(255,249,232,int(245*p2)),outline=GOLD,width=4)
                centered(d,"Спасибо!",y2+20,f_bubble,NAVY,cx=x2+125)
        if 14.0 <= t < 16.7:
            centered(d,"ИСТОРИЯ ВИДНА 24 ЧАСА",220,f_hook,CREAM)

        # Hold a functional, crisp QR at the end; the final card expands over the same animated scene.
        if t >= 17.0:
            q=ease((t-17.0)/.65)
            veil=Image.new("RGBA",(W,H),(5,16,39,int(206*q)))
            frame.alpha_composite(veil)
            d=ImageDraw.Draw(frame)
            a=int(255*q)
            centered(d,"ПОКАЖИ ДРУГУ APU",230,f_brand,(*CREAM,a))
            centered(d,"Скачать приложение для Android",320,f_body,(*TEAL,a))
            side=int(650*(.92+.08*q))
            code=qr.resize((side-92,side-92),Image.Resampling.NEAREST)
            card=Image.new("RGBA",(side,side),(255,251,237,int(255*q)))
            cd=ImageDraw.Draw(card)
            cd.rounded_rectangle((0,0,side-1,side-1),radius=35,outline=(*GOLD,int(255*q)),width=7)
            card.alpha_composite(code.convert("RGBA"),((side-code.width)//2,(side-code.height)//2))
            frame.alpha_composite(card,(W//2-side//2,445+int(22*(1-q))))
            d=ImageDraw.Draw(frame)
            centered(d,"СДЕЛАЙТЕ СКРИНШОТ QR-КОДА",1150,f_bubble,(*GOLD,a))
            centered(d,"чтобы сохранить ссылку",1205,f_body,(*CREAM,a))
            centered(d,"apu.clan.su/downloads/app-release.apk",1290,f_url,(*TEAL,a))

        if i == 12:
            frame.convert("RGB").save(OUT/"apu-tiktok-episode2-cover.jpg",quality=92)
        elif i == int(20.0*FPS):
            frame.convert("RGB").save(OUT/"apu-tiktok-episode2-qr-preview.jpg",quality=94)
        proc.stdin.write(frame.convert("RGB").tobytes())

    proc.stdin.close()
    error=proc.stderr.read().decode(errors="replace")
    code=proc.wait()
    if code:
        raise SystemExit(f"ffmpeg failed ({code}): {error}")
    print(OUT/"apu-tiktok-episode2-stories-24s.mp4")


if __name__ == "__main__":
    main()
