"""Contact sheet of the couchtab icon package. Usage: python3 -I preview.py <pkg_dir> <out.png>"""
import os
import sys

from PIL import Image, ImageDraw, ImageFont

PKG, OUT = sys.argv[1], sys.argv[2]
BG = (226, 224, 219)
W = 2000
sheet = Image.new("RGB", (W, 1580), BG)
d = ImageDraw.Draw(sheet)
try:
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 18)
except OSError:
    font = ImageFont.load_default()


def put(rel, x, y, w=None, label=None):
    im = Image.open(os.path.join(PKG, rel)).convert("RGBA")
    if w:
        im = im.resize((w, int(im.height * w / im.width)), Image.LANCZOS)
    sheet.paste(im, (x, y), im)
    d.text((x, y + im.height + 8), label or f"{rel}  ({Image.open(os.path.join(PKG, rel)).size[0]}x{Image.open(os.path.join(PKG, rel)).size[1]})",
           fill=(40, 40, 40), font=font)
    return im.height


# row 1: banners
put("google-play/tv-banner-1280x720.png", 40, 40, 640)
put("android-tv/res/mipmap-xhdpi/ic_banner.png", 720, 40, None)
put("android-tv/res/mipmap-mdpi/ic_banner.png", 720, 280, None)
put("samsung-tizen/icon-512x423.png", 1100, 40, 380)
put("svg_preview_light.png" if os.path.exists(os.path.join(PKG, "svg_preview_light.png")) else "png/couchtab-logo-on-light-1200.png", 1520, 60, 440)

# row 2: launcher icons at real size
x = 40
for dname in ("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi"):
    rel = f"android-tv/res/mipmap-{dname}/ic_launcher.png"
    im = Image.open(os.path.join(PKG, rel))
    put(rel, x, 480, None, f"{dname} {im.size[0]}")
    x += im.size[0] + 40
put("android-tv/adaptive-layers/ic_launcher_foreground.png", x + 20, 480, 240, "adaptive fg (108dp)")
# simulate circle mask on adaptive icon
fg = Image.open(os.path.join(PKG, "android-tv/adaptive-layers/ic_launcher_foreground.png")).convert("RGBA").resize((240, 240))
bg = Image.new("RGBA", (240, 240), (15, 17, 21, 255))
bg.alpha_composite(fg)
mask = Image.new("L", (240, 240), 0)
ImageDraw.Draw(mask).ellipse((24, 24, 216, 216), fill=255)  # 72dp visible of 108
circ = Image.new("RGBA", (240, 240), (0, 0, 0, 0))
circ.paste(bg, (0, 0), mask)
sheet.paste(circ, (x + 300, 480), circ)
d.text((x + 300, 730), "adaptive, circle mask", fill=(40, 40, 40), font=font)

# row 3: web + small
y3 = 870
x = 40
for rel in ("web/icon-512.png", "web/icon-maskable-512.png", "web/apple-touch-icon.png", "lg-webos/largeIcon_130x130.png",
            "lg-webos/icon_80x80.png"):
    im = Image.open(os.path.join(PKG, rel))
    w = 200 if im.size[0] > 200 else None
    put(rel, x, y3, w, os.path.basename(rel))
    x += (w or im.size[0]) + 40
ico = Image.open(os.path.join(PKG, "web/favicon.ico"))
for s in (48, 32, 16):
    ico.size = (s, s)
    im = ico.copy().convert("RGBA")
    sheet.paste(im, (x, y3), im)
    big = im.resize((s * 4, s * 4), Image.NEAREST)
    sheet.paste(big, (x, y3 + 70), big)
    d.text((x, y3 + 80 + s * 4), f"ico {s}", fill=(40, 40, 40), font=font)
    x += max(s * 4, 60) + 30

# row 4: fire tv + samsung logo + splash
y4 = 1200
put("fire-tv/app-icon-1280x720.png", 40, y4, 420, "fire-tv app-icon 1280x720")
put("fire-tv/background-1920x1080.jpg", 500, y4, 420, "fire-tv background")
lg = Image.open(os.path.join(PKG, "samsung-tizen/logo-1920x1080.png")).convert("RGBA").resize((420, 236))
chk = Image.new("RGBA", (420, 236), (60, 64, 72, 255))
chk.alpha_composite(lg)
sheet.paste(chk, (960, y4))
d.text((960, y4 + 244), "samsung logo (transparent)", fill=(40, 40, 40), font=font)
put("lg-webos/splash_1920x1080.png", 1420, y4, 420, "webOS splash")
sheet.save(OUT)
print(OUT)
