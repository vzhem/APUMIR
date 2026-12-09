#!/usr/bin/env python3
"""Render episode 3: lively 2D APU call story with the recurring circle-head characters."""
from pathlib import Path
import math
import subprocess

from PIL import Image, ImageDraw, ImageFont, ImageOps, ImageFilter
import imageio_ffmpeg

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "design" / "video"
ASSET = OUT / "assets"
VOICE = OUT / "apu-tiktok-episode3-calls-ru.mp3"
W, H, FPS, DURATION = 1080, 1920, 25, 21.0
N = int(FPS * DURATION)
NAVY = (8, 25, 57)
BLUE = (30, 91, 164)
GOLD = (244, 190, 77)
CREAM = (255, 246, 224)
TEAL = (91, 179, 173)
WHITE = (255, 255, 255)
DARK = (22, 26, 34)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def clamp(v): return max(0.0, min(1.0, v))
def ease(v):
    v=clamp(v)
    return v*v*(3-2*v)
def ft(px,bold=False): return ImageFont.truetype(BOLD if bold else FONT,px)
def gray(rgb):
    g=int(.299*rgb[0]+.587*rgb[1]+.114*rgb[2])
    return (g,g,g)
def centered(d,text,y,font,color,cx=W//2):
    b=d.textbbox((0,0),text,font=font)
    d.text((cx-(b[2]-b[0])/2-b[0],y),text,font=font,fill=color)
def roundbox(d,xy,r,fill,outline=DARK,width=6):
    d.rounded_rectangle(xy,radius=r,fill=fill,outline=outline,width=width)


def character(d,cx,ground,is_hero,t,connected,answer):
    # Hero stays navy/gold on the right; friend stays teal/blue on the left across episodes.
    hero=is_hero
    body=NAVY if hero else BLUE
    accent=GOLD if hero else TEAL
    skin=(255,229,193)
    bounce=int(24*math.sin((t-7.0)*7.4)*connected) if t>7 else 0
    headx=cx+int(5*math.sin(t*2.2+(0 if hero else .8)))
    heady=ground-780+bounce+int(5*math.sin(t*2.7))
    # Feet/legs
    draw_leg_y=ground-178
    d.line((cx-45,ground-300+bounce,cx-75,draw_leg_y+bounce),fill=body,width=48)
    d.line((cx+45,ground-300+bounce,cx+74,draw_leg_y+bounce),fill=body,width=48)
    d.ellipse((cx-133,draw_leg_y-30+bounce,cx-43,draw_leg_y+30+bounce),fill=accent,outline=DARK,width=5)
    d.ellipse((cx+42,draw_leg_y-30+bounce,cx+132,draw_leg_y+30+bounce),fill=accent,outline=DARK,width=5)
    # Body and badge
    roundbox(d,(cx-126,ground-575+bounce,cx+126,ground-275+bounce),82,body,DARK,7)
    d.rounded_rectangle((cx-84,ground-501+bounce,cx+84,ground-477+bounce),radius=10,fill=accent)
    if hero:
        d.ellipse((cx+65,ground-545+bounce,cx+105,ground-505+bounce),fill=GOLD,outline=DARK,width=4)
    # Greeting arm lifts and waves after the call connects.
    wave=int(55*math.sin(t*8.5)) if connected>0.35 else 0
    if hero:
        arm_end=(cx+225,ground-730+bounce-wave)
        elbow=(cx+150,ground-540+bounce-wave//3)
        start=(cx+96,ground-515+bounce)
    else:
        arm_end=(cx-225,ground-715+bounce-wave)
        elbow=(cx-150,ground-540+bounce-wave//3)
        start=(cx-96,ground-515+bounce)
    d.line((start,elbow,arm_end),fill=body,width=55,joint="curve")
    d.ellipse((arm_end[0]-27,arm_end[1]-27,arm_end[0]+27,arm_end[1]+27),fill=skin,outline=DARK,width=5)
    # Phone-holding hand; friend raises the phone on the incoming ring.
    if hero:
        phone=(626,ground-570+bounce)
        elbow2=(cx-140,ground-520+bounce)
        start2=(cx-97,ground-552+bounce)
    else:
        lift=ease((t-3.6)/2.8)
        phone=(455,ground-490-int(90*lift)+bounce)
        elbow2=(cx+145,ground-485-int(50*lift)+bounce)
        start2=(cx+96,ground-550+bounce)
    d.line((start2,elbow2,phone),fill=body,width=55,joint="curve")
    d.ellipse((phone[0]-27,phone[1]-27,phone[0]+27,phone[1]+27),fill=skin,outline=DARK,width=5)
    # Circle head, memorable curl, simple face. Mouth moves as if speaking during the call.
    rad=141 if hero else 136
    d.ellipse((headx-rad,heady-rad,headx+rad,heady+rad),fill=skin,outline=DARK,width=8)
    if hero:
        d.arc((headx-42,heady-rad-22,headx+45,heady-rad+60),180,500,fill=GOLD,width=18)
    eye_y=heady-4
    d.ellipse((headx-55,eye_y-13,headx-35,eye_y+14),fill=DARK)
    wink=(int(t*3)%8==0 and connected>.65)
    if wink and not hero:
        d.arc((headx+28,eye_y-12,headx+72,eye_y+18),180,355,fill=DARK,width=7)
    else:
        d.ellipse((headx+38,eye_y-13,headx+58,eye_y+14),fill=DARK)
    talking=connected>.4 and int(t*5)%2==0
    if talking:
        d.ellipse((headx-22,heady+43,headx+25,heady+95),fill=(74,35,35))
    else:
        d.arc((headx-43,heady+42,headx+44,heady+105),5,175,fill=(55,27,25),width=9)
    return phone


def phone(d,center,kind,t):
    x,y=center
    w,h=112,188
    roundbox(d,(x-w//2,y-h//2,x+w//2,y+h//2),20,(18,23,32),DARK,5)
    roundbox(d,(x-w//2+8,y-h//2+10,x+w//2-8,y+h//2-10),12,(250,249,242),DARK,2)
    # Every phone has a simple, legible call UI built from shapes, not generated text.
    d.ellipse((x-11,y-h//2+6,x+11,y-h//2+12),fill=(110,110,110))
    if kind=="calling":
        d.ellipse((x-23,y-46,x+23,y),fill=(30,91,164),outline=GOLD,width=4)
        d.ellipse((x-11,y-33,x-5,y-27),fill=CREAM)
        d.ellipse((x+5,y-33,x+11,y-27),fill=CREAM)
        d.arc((x-12,y-21,x+12,y-4),5,175,fill=CREAM,width=3)
        # outgoing call ring grows and fades
        r=25+int(9*(.5+.5*math.sin(t*7)))
        d.arc((x-r,y-47-r,x+r,y-47+r),t*105,t*105+265,fill=GOLD,width=4)
        d.ellipse((x-20,y+46,x+20,y+86),fill=(55,184,112))
        d.arc((x-9,y+53,x+10,y+76),200,340,fill=WHITE,width=4)
    elif kind=="incoming":
        d.ellipse((x-25,y-48,x+25,y+2),fill=(30,91,164),outline=GOLD,width=4)
        d.ellipse((x-21,y+39,x+21,y+81),fill=(62,185,108))
        d.arc((x-10,y+44,x+10,y+70),200,340,fill=WHITE,width=4)
        d.ellipse((x-21,y+92,x+21,y+134),fill=(221,76,84))
        d.line((x-8,y+104,x+8,y+120),fill=WHITE,width=4)
        d.line((x+8,y+104,x-8,y+120),fill=WHITE,width=4)
    else: # connected video call
        d.rounded_rectangle((x-40,y-65,x+40,y+37),radius=9,fill=(36,79,121))
        d.ellipse((x-16,y-48,x+16,y-16),fill=(255,225,190))
        d.arc((x-24,y-11,x+24,y+31),180,360,fill=(255,225,190),width=11)
        d.ellipse((x-21,y+56,x+21,y+98),fill=(62,185,108))
        d.arc((x-10,y+60,x+10,y+84),200,340,fill=WHITE,width=4)
        d.ellipse((x+24,y+67,x+43,y+86),fill=(226,82,95))


def main():
    qr=Image.open(ASSET/"apk-qr.png").convert("RGB")
    f_hook=ft(56,True); f_title=ft(62,True); f_sub=ft(36); f_small=ft(30,True)
    f_bubble=ft(34,True); f_brand=ft(72,True); f_url=ft(25)
    ffmpeg=imageio_ffmpeg.get_ffmpeg_exe()
    cmd=[ffmpeg,"-y","-hide_banner","-loglevel","error",
         "-f","rawvideo","-pix_fmt","rgb24","-s",f"{W}x{H}","-r",str(FPS),"-i","-",
         "-i",str(VOICE),"-af","loudnorm=I=-16:LRA=11:TP=-1",
         "-c:v","libx264","-preset","medium","-crf","18","-pix_fmt","yuv420p",
         "-c:a","aac","-b:a","160k","-ar","48000","-movflags","+faststart",
         "-t",str(DURATION),str(OUT/"apu-tiktok-episode3-calls-21s.mp4")]
    proc=subprocess.Popen(cmd,stdin=subprocess.PIPE,stderr=subprocess.PIPE)
    ground=1515

    for i in range(N):
        t=i/FPS
        color=Image.new("RGB",(W,H),(11,28,59)); d=ImageDraw.Draw(color)
        # Two separate homes, kept in one continuous scene; a central channel joins them on answer.
        for y in range(0,H,8):
            p=y/H
            c=(int(19-6*p),int(47-15*p),int(82-15*p))
            d.rectangle((0,y,W,y+8),fill=c)
        # Window frames and city lights, one per friend.
        d.rounded_rectangle((38,340,508,995),radius=24,fill=(26,62,98),outline=(121,157,176),width=10)
        d.rounded_rectangle((572,340,1042,995),radius=24,fill=(26,62,98),outline=(121,157,176),width=10)
        d.line((274,340,274,995),fill=(121,157,176),width=8)
        d.line((808,340,808,995),fill=(121,157,176),width=8)
        d.line((38,665,508,665),fill=(121,157,176),width=8)
        d.line((572,665,1042,665),fill=(121,157,176),width=8)
        for k in range(28):
            x=60+(k*71)%960; y=380+(k*89)%450
            r=4+(k%3)
            d.ellipse((x-r,y-r,x+r,y+r),fill=(233,195,112))
        # Room edges and seats
        d.rectangle((0,ground,W,H),fill=(13,38,69))
        d.line((0,ground,W,ground),fill=(215,184,125),width=8)
        d.rounded_rectangle((90,1270,470,1327),radius=18,fill=(73,106,126),outline=DARK,width=6)
        d.rounded_rectangle((610,1270,990,1327),radius=18,fill=(73,106,126),outline=DARK,width=6)
        d.line((140,1320,125,1500),fill=DARK,width=18); d.line((420,1320,440,1500),fill=DARK,width=18)
        d.line((660,1320,640,1500),fill=DARK,width=18); d.line((950,1320,970,1500),fill=DARK,width=18)

        connected=ease((t-6.8)/1.3)
        if t>8.2: connected=1.0
        answer=ease((t-4.7)/1.3)
        if t>6.0: answer=1.0
        # Ringing phone jitters; call connect makes both characters bounce and wave.
        ring_jitter=math.sin(t*34)*10*(1-ease((t-4.8)/.8)) if 2.7<t<5.3 else 0
        friend_x=285+int(6*math.sin(t*1.8))
        hero_x=795+int(6*math.sin(t*2.0+.5))
        friend_phone_y=int(1010-100*ease((t-3.9)/1.6))
        hero_phone_y=int(1010-105*ease((t-1.8)/1.2))
        fp=character(d,friend_x,ground,False,t,connected,answer)
        hp=character(d,hero_x,ground,True,t,connected,answer)
        # Ring vibration shakes only the receiver's phone before answer.
        fp=(fp[0]+int(ring_jitter),fp[1])
        phone(d,hp,"video" if connected>.7 else "calling",t)
        phone(d,fp,"video" if connected>.7 else "incoming",t)

        # Grayscale opening -> APU colors flow from the outgoing call to the answering friend.
        if t<2.7:
            boundary=W+150
        elif t<3.7:
            boundary=1240-450*ease((t-2.7)/1.0)
        elif t<8.4:
            boundary=790-540*ease((t-3.7)/(8.4-3.7))
        else:
            boundary=-150
        bw=ImageOps.grayscale(color).convert("RGB")
        row=Image.new("L",(W,1)); row.putdata([int(255*clamp((x-(boundary-32))/64)) for x in range(W)])
        frame=Image.composite(color,bw,row.resize((W,H),Image.Resampling.NEAREST)).convert("RGBA")
        d=ImageDraw.Draw(frame)

        # Sound/ring waves travel between the two rooms, then settle into a clear call link.
        if 2.8<=t<7.0:
            p=ease((t-2.8)/4.2)
            for k in range(3):
                cx=550; cy=850; r=35+int(((t*110+k*80)%320))
                d.arc((cx-r,cy-r,cx+r,cy+r),200,340,fill=(255,207,103,int(220*(1-p*.35))),width=6)
        if t>=6.8:
            p=.5+.5*math.sin(t*4)
            d.line((500,880,580,880),fill=(255,216,127,int(130+110*p)),width=6)
            for x in (510,540,570):
                d.ellipse((x-6,874,x+6,886),fill=(255,246,224,int(190+65*p)))

        # App call controls flash on both phones; friend taps answer.
        if 3.0<t<5.5:
            p=.55+.45*math.sin(t*9)
            d.ellipse((fp[0]-30,fp[1]+48,fp[0]+30,fp[1]+108),outline=(111,238,165,int(230*p)),width=7)
        # The live video preview pops up between characters after accept.
        if 7.4<=t<15.2:
            q=ease((t-7.4)/.55)
            panel=Image.new("RGBA",(300,210),(7,21,46,int(232*q)))
            pd=ImageDraw.Draw(panel)
            pd.rounded_rectangle((1,1,298,208),radius=26,outline=(*GOLD,int(255*q)),width=5)
            # two tiny live faces whose mouths move in alternation
            for j,(cx,cy) in enumerate([(96,88),(206,88)]):
                dy=int(5*math.sin(t*7+j))
                pd.ellipse((cx-38,cy-38+dy,cx+38,cy+38+dy),fill=(255,228,195,int(255*q)),outline=(22,26,35,int(255*q)),width=4)
                pd.ellipse((cx-13,cy-6+dy,cx-5,cy+3+dy),fill=(25,25,25,int(255*q)))
                pd.ellipse((cx+7,cy-6+dy,cx+15,cy+3+dy),fill=(25,25,25,int(255*q)))
                pd.arc((cx-12,cy+8+dy,cx+14,cy+27+dy),5,175,fill=(55,27,25,int(255*q)),width=3)
            panel_y=715-int(20*math.sin((t-7.4)*3))
            frame.alpha_composite(panel,(390,panel_y))
            d=ImageDraw.Draw(frame)
            # animated camera-on ring
            r=173+int(7*math.sin(t*5))
            d.arc((hero_x-r,735-r,hero_x+r,735+r),int(t*95)%360,int(t*95)%360+245,fill=(255,205,94,220),width=9)

        # Dialogue bubbles bounce in, then remain briefly while the figures gesture.
        if 8.1<=t<12.0:
            p=ease((t-8.1)/.35); y=470-int(11*math.sin(min(1,(t-8.1)*3)*math.pi))
            d.rounded_rectangle((106,y,365,y+74),radius=32,fill=(255,249,232,int(245*p)),outline=GOLD,width=4)
            centered(d,"Привет!",y+17,f_bubble,NAVY,cx=235)
        if 9.5<=t<13.4:
            p=ease((t-9.5)/.35); y=470-int(11*math.sin(min(1,(t-9.5)*3)*math.pi))
            d.rounded_rectangle((706,y,982,y+74),radius=32,fill=(255,249,232,int(245*p)),outline=GOLD,width=4)
            centered(d,"О, привет!",y+17,f_bubble,NAVY,cx=844)

        # Short copy remains clear of faces and phones.
        if t<2.5:
            centered(d,"ХОЧЕШЬ УСЛЫШАТЬ ДРУГА?",205,f_hook,CREAM)
        elif 2.5<=t<6.7:
            centered(d,"ПОЗВОНИ ПРЯМО ИЗ APU",205,f_title,GOLD)
            centered(d,"нажми трубку в чате",287,f_sub,CREAM)
        elif 6.7<=t<10.9:
            centered(d,"ОТВЕТИЛ — И ВЫ УЖЕ ВМЕСТЕ",205,f_hook,CREAM)
        elif 10.9<=t<15.5:
            centered(d,"СЛЫШЬ ДРУГА ИЛИ ВКЛЮЧИ КАМЕРУ",205,f_hook,CREAM)

        # A real download QR closes the episode; the characters keep a subtle wave behind it.
        if t>=15.0:
            q=ease((t-15.0)/.7)
            veil=Image.new("RGBA",(W,H),(4,14,35,int(208*q)))
            frame.alpha_composite(veil)
            d=ImageDraw.Draw(frame); a=int(255*q)
            centered(d,"ПОЗВОНИ ДРУГУ В APU",205,f_brand,(*CREAM,a))
            centered(d,"Скачать приложение для Android",295,f_sub,(*TEAL,a))
            side=int(650*(.92+.08*q)); code=qr.resize((side-92,side-92),Image.Resampling.NEAREST)
            card=Image.new("RGBA",(side,side),(255,251,237,int(255*q)))
            cd=ImageDraw.Draw(card); cd.rounded_rectangle((0,0,side-1,side-1),radius=36,outline=(*GOLD,int(255*q)),width=7)
            card.alpha_composite(code.convert("RGBA"),((side-code.width)//2,(side-code.height)//2))
            frame.alpha_composite(card,(W//2-side//2,420+int(22*(1-q))))
            d=ImageDraw.Draw(frame)
            centered(d,"СДЕЛАЙТЕ СКРИНШОТ QR-КОДА",1120,f_small,(*GOLD,a))
            centered(d,"чтобы сохранить ссылку",1175,f_sub,(*CREAM,a))
            centered(d,"apu.clan.su/downloads/app-release.apk",1260,f_url,(*TEAL,a))

        if i==12:
            frame.convert("RGB").save(OUT/"apu-tiktok-episode3-cover.jpg",quality=92)
        elif i==int(18.5*FPS):
            frame.convert("RGB").save(OUT/"apu-tiktok-episode3-qr-preview.jpg",quality=94)
        proc.stdin.write(frame.convert("RGB").tobytes())

    proc.stdin.close(); err=proc.stderr.read().decode(errors="replace"); code=proc.wait()
    if code: raise SystemExit(f"ffmpeg failed ({code}): {err}")
    print(OUT/"apu-tiktok-episode3-calls-21s.mp4")

if __name__=="__main__": main()
