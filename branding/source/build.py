"""Build the couchtab icon package.

Usage: python3 -I build.py <font.woff> <out_dir>
"""
import io
import json
import os
import subprocess
import sys

from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from PIL import Image

FONT_PATH, OUT = sys.argv[1], sys.argv[2]

INK = "#0F1115"
PAPER = "#F4F2EE"
GREEN = "#14965A"
WHITE = "#FFFFFF"
NAME = "couchtab"

# ---------------------------------------------------------------- wordmark
font = TTFont(FONT_PATH)
UPM = font["head"].unitsPerEm
GS = font.getGlyphSet()
CMAP = font.getBestCmap()
TRACK = -0.06  # em, same as the canvas design


def wordmark_path(size, x0, baseline):
    """Return (svg path d, bounds) of NAME at font size `size`, left at x0, baseline y."""
    s = size / UPM
    adv = 600 + TRACK * UPM
    pen = SVGPathPen(GS)
    bpen = BoundsPen(GS)
    for i, ch in enumerate(NAME):
        g = CMAP[ord(ch)]
        t = (s, 0, 0, -s, x0 + i * adv * s, baseline)
        GS[g].draw(TransformPen(pen, t))
        GS[g].draw(TransformPen(bpen, t))
    return pen.getCommands(), bpen.bounds


# measure the wordmark at 1000 px once (bounds relative to x0=0, baseline=0)
_, WB = wordmark_path(1000, 0, 0)  # xmin, ymin, xmax, ymax at size 1000

# ---------------------------------------------------------------- mark
# Mark geometry lives in a 140 x 110 box (same as the canvas design).
MARK_W, MARK_H = 140, 110
MARK_CX, MARK_CY = 70, 55


def mark_elems(stroke, accent, sw=10, simple=False):
    """Inner SVG elements of the mark in its 140x110 space."""
    if simple:  # for 16-24 px: no stand, heavier strokes, longer slash
        return (
            f'<g fill="none" stroke="{stroke}" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round">'
            '<path d="M50 14H30L10 46L30 78H50"/><path d="M90 14H110L130 46L110 78H90"/></g>'
            f'<path d="M80 22L60 70" fill="none" stroke="{accent}" stroke-width="{sw}" stroke-linecap="round"/>'
        )
    return (
        f'<g fill="none" stroke="{stroke}" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round">'
        '<path d="M50 14H30L10 46L30 78H50"/><path d="M90 14H110L130 46L110 78H90"/>'
        '<path d="M56 96H84"/></g>'
        f'<path d="M80 26L60 66" fill="none" stroke="{accent}" stroke-width="{sw}" stroke-linecap="round"/>'
    )


def mark_bounds(sw=10, simple=False):
    h = sw / 2
    bottom = (78 if simple else 96) + h
    return (10 - h, 14 - h, 130 + h, bottom)  # x0, y0, x1, y1


def placed_mark(stroke, accent, cx, cy, width, sw=10, simple=False):
    """Mark scaled so its visual width == width, visually centred on (cx, cy)."""
    x0, y0, x1, y1 = mark_bounds(sw, simple)
    s = width / (x1 - x0)
    tx = cx - (x0 + x1) / 2 * s
    ty = cy - (y0 + y1) / 2 * s
    return f'<g transform="translate({tx:.3f} {ty:.3f}) scale({s:.5f})">{mark_elems(stroke, accent, sw, simple)}</g>', s


def svg_doc(w, h, body, bg=None, radius=0):
    rect = ""
    if bg:
        rect = f'<rect width="{w}" height="{h}" rx="{radius}" fill="{bg}"/>'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" '
            f'viewBox="0 0 {w} {h}">{rect}{body}</svg>')


# ---------------------------------------------------------------- lockups
def lockup(stroke, accent, text, cx, cy, width, sw=10):
    """Horizontal lockup (mark + wordmark) of total visual width `width`, centred on (cx, cy)."""
    x0, y0, x1, y1 = mark_bounds(sw)
    mark_w_u, mark_h_u = x1 - x0, y1 - y0
    # proportions in mark units: font size = 0.62 * 110 box height, gap = 0.2 * box height
    fs_u = 0.62 * MARK_H
    gap_u = 0.20 * MARK_H
    word_w_u = (WB[2] - WB[0]) * fs_u / 1000
    total_u = mark_w_u + gap_u + word_w_u
    k = width / total_u  # px per mark unit
    left = cx - width / 2
    mark_svg, _ = placed_mark(stroke, accent, left + mark_w_u * k / 2, cy, mark_w_u * k, sw)
    fs = fs_u * k
    # vertically centre the glyph ink box on cy
    gy0, gy1 = WB[1] * fs / 1000, WB[3] * fs / 1000  # ink top/bottom relative to baseline (y-down)
    baseline = cy - (gy1 + gy0) / 2
    tx = left + (mark_w_u + gap_u) * k - WB[0] * fs / 1000
    d, _ = wordmark_path(fs, tx, baseline)
    height = max(mark_h_u * k, (gy1 - gy0))
    return mark_svg + f'<path d="{d}" fill="{text}"/>', height


def stacked(stroke, accent, text, cx, cy, width, sw=10):
    """Mark above wordmark; `width` is the wordmark width."""
    fs = width / ((WB[2] - WB[0]) / 1000)
    gy0, gy1 = WB[1] * fs / 1000, WB[3] * fs / 1000
    word_h = gy1 - gy0
    x0, y0, x1, y1 = mark_bounds(sw)
    mark_w = width * 0.62
    mark_h = mark_w * (y1 - y0) / (x1 - x0)
    gap = word_h * 0.55
    total = mark_h + gap + word_h
    top = cy - total / 2
    mark_svg, _ = placed_mark(stroke, accent, cx, top + mark_h / 2, mark_w, sw)
    baseline = top + mark_h + gap - gy0
    tx = cx - width / 2 - WB[0] * fs / 1000
    d, _ = wordmark_path(fs, tx, baseline)
    return mark_svg + f'<path d="{d}" fill="{text}"/>'


# ---------------------------------------------------------------- composers
def app_icon_svg(size, radius_ratio=0.0, mark_ratio=None, bg=INK, stroke=PAPER, accent=GREEN):
    if size <= 24:
        sw, simple, ratio = 18, True, 0.9
    elif size <= 64:
        sw, simple, ratio = 12, False, 0.74
    else:
        sw, simple, ratio = 10, False, 0.62
    if mark_ratio:
        ratio = mark_ratio
    m, _ = placed_mark(stroke, accent, size / 2, size / 2, size * ratio, sw, simple)
    return svg_doc(size, size, m, bg=bg, radius=size * radius_ratio)


def banner_svg(w, h, width_ratio=0.66, bg=INK):
    body, _ = lockup(PAPER, GREEN, PAPER, w / 2, h / 2, w * width_ratio)
    return svg_doc(w, h, body, bg=bg)


# ---------------------------------------------------------------- io helpers
def path(*parts):
    p = os.path.join(OUT, *parts)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    return p


def write(rel, text):
    with open(path(*rel.split("/")), "w", encoding="utf-8") as f:
        f.write(text)


def render(svg, w, h):
    png = subprocess.run(["rsvg-convert", "-w", str(w), "-h", str(h), "-f", "png"],
                         input=svg.encode(), capture_output=True, check=True).stdout
    return Image.open(io.BytesIO(png)).convert("RGBA")


def save_png(rel, svg, w, h, opaque=False):
    im = render(svg, w, h)
    if opaque:
        im = im.convert("RGB")
    im.save(path(*rel.split("/")), optimize=True)
    return im


def save_jpg(rel, svg, w, h):
    render(svg, w, h).convert("RGB").save(path(*rel.split("/")), quality=92, optimize=True)


# ================================================================= MASTER SVG
def tight_mark_svg(stroke, accent, sw=10):
    x0, y0, x1, y1 = mark_bounds(sw)
    pad = 4
    w, h = x1 - x0 + 2 * pad, y1 - y0 + 2 * pad
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{x0 - pad} {y0 - pad} {w} {h}" '
            f'width="{w * 4:.0f}" height="{h * 4:.0f}">{mark_elems(stroke, accent, sw)}</svg>')


def tight_lockup_svg(stroke, accent, text, bg=None):
    W = 1200
    body, hgt = lockup(stroke, accent, text, W / 2, 200, W - 80)
    H = 400
    # crop vertically around the content
    top = 200 - hgt / 2 - 40
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 {top:.2f} {W} {hgt + 80:.2f}" '
            f'width="{W}" height="{hgt + 80:.0f}">'
            + (f'<rect x="0" y="{top:.2f}" width="{W}" height="{hgt + 80:.2f}" fill="{bg}"/>' if bg else "")
            + body + "</svg>")


def tight_stacked_svg(stroke, accent, text):
    W, H = 800, 800
    body = stacked(stroke, accent, text, W / 2, H / 2, 560)
    return svg_doc(W, H, body)


masters = {
    "svg/couchtab-mark-on-dark.svg": tight_mark_svg(PAPER, GREEN),
    "svg/couchtab-mark-on-light.svg": tight_mark_svg(INK, GREEN),
    "svg/couchtab-mark-mono-white.svg": tight_mark_svg(WHITE, WHITE),
    "svg/couchtab-mark-mono-black.svg": tight_mark_svg("#000000", "#000000"),
    "svg/couchtab-logo-on-dark.svg": tight_lockup_svg(PAPER, GREEN, PAPER),
    "svg/couchtab-logo-on-light.svg": tight_lockup_svg(INK, GREEN, INK),
    "svg/couchtab-logo-mono-white.svg": tight_lockup_svg(WHITE, WHITE, WHITE),
    "svg/couchtab-logo-mono-black.svg": tight_lockup_svg("#000000", "#000000", "#000000"),
    "svg/couchtab-logo-stacked-on-dark.svg": tight_stacked_svg(PAPER, GREEN, PAPER),
    "svg/couchtab-logo-stacked-on-light.svg": tight_stacked_svg(INK, GREEN, INK),
    "svg/couchtab-app-icon.svg": app_icon_svg(1024),
}
for rel, svg in masters.items():
    write(rel, svg)

# ================================================================= ANDROID TV
DENS = [("mdpi", 1), ("hdpi", 1.5), ("xhdpi", 2), ("xxhdpi", 3), ("xxxhdpi", 4)]
for d, r in DENS:
    s = int(80 * r)
    save_png(f"android-tv/res/mipmap-{d}/ic_launcher.png", app_icon_svg(s, radius_ratio=0.18), s, s)
    bw, bh = int(160 * r), int(90 * r)
    save_png(f"android-tv/res/mipmap-{d}/ic_banner.png", banner_svg(bw, bh), bw, bh, opaque=True)

# adaptive icon: 108 dp layers, keep the mark inside the 66 dp safe circle
x0, y0, x1, y1 = mark_bounds(10)
VERTS = [(50, 14), (30, 14), (10, 46), (30, 78), (50, 78), (90, 14), (110, 14), (130, 46),
         (110, 78), (90, 78), (56, 96), (84, 96), (80, 26), (60, 66)]
far = max(((x - MARK_CX) ** 2 + (y - MARK_CY) ** 2) ** 0.5 for x, y in VERTS) + 5  # + stroke radius
scale = round(31 / far, 4)  # radius 31 dp < 33 dp safe radius
tx = round(54 - MARK_CX * scale, 3)
ty = round(54 - MARK_CY * scale, 3)
fg_xml = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- couchtab adaptive icon foreground: 108 x 108 dp, mark inside the 66 dp safe zone -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:scaleX="{scale}"
        android:scaleY="{scale}"
        android:translateX="{tx}"
        android:translateY="{ty}">
        <path
            android:pathData="M50,14H30L10,46L30,78H50"
            android:strokeColor="{PAPER}"
            android:strokeWidth="10"
            android:strokeLineCap="round"
            android:strokeLineJoin="round" />
        <path
            android:pathData="M90,14H110L130,46L110,78H90"
            android:strokeColor="{PAPER}"
            android:strokeWidth="10"
            android:strokeLineCap="round"
            android:strokeLineJoin="round" />
        <path
            android:pathData="M56,96H84"
            android:strokeColor="{PAPER}"
            android:strokeWidth="10"
            android:strokeLineCap="round" />
        <path
            android:pathData="M80,26L60,66"
            android:strokeColor="{GREEN}"
            android:strokeWidth="10"
            android:strokeLineCap="round" />
    </group>
</vector>
'''
write("android-tv/res/drawable/ic_launcher_foreground.xml", fg_xml)
write("android-tv/res/values/ic_launcher_background.xml",
      f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">{INK}</color>\n</resources>\n')
write("android-tv/res/mipmap-anydpi-v26/ic_launcher.xml",
      '<?xml version="1.0" encoding="utf-8"?>\n'
      '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
      '    <background android:drawable="@color/ic_launcher_background" />\n'
      '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
      '</adaptive-icon>\n')
# PNG versions of the adaptive layers (432 px = 108 dp @ xxxhdpi) for design tools
fg_png_svg = svg_doc(432, 432, f'<g transform="scale(4)"><g transform="translate({tx} {ty}) scale({scale})">'
                     f'{mark_elems(PAPER, GREEN, 10)}</g></g>')
save_png("android-tv/adaptive-layers/ic_launcher_foreground.png", fg_png_svg, 432, 432)
save_png("android-tv/adaptive-layers/ic_launcher_background.png", svg_doc(432, 432, "", bg=INK), 432, 432, opaque=True)
write("android-tv/AndroidManifest-snippet.xml",
      '<!-- Inside <application> in AndroidManifest.xml -->\n'
      '<application\n'
      '    android:icon="@mipmap/ic_launcher"\n'
      '    android:banner="@mipmap/ic_banner"\n'
      '    ... >\n')

# ================================================================= GOOGLE PLAY
save_png("google-play/icon-512.png", app_icon_svg(512), 512, 512)  # Play wants 32-bit PNG
save_png("google-play/tv-banner-1280x720.png", banner_svg(1280, 720), 1280, 720, opaque=True)

# ================================================================= FIRE TV
save_png("fire-tv/app-icon-1280x720.png", banner_svg(1280, 720), 1280, 720, opaque=True)
save_png("fire-tv/icon-512.png", app_icon_svg(512, radius_ratio=0.18), 512, 512)
save_png("fire-tv/icon-114.png", app_icon_svg(114, radius_ratio=0.18), 114, 114)
bg_mark, _ = placed_mark("#1A1D24", "#1A1D24", 1520, 560, 900)
save_jpg("fire-tv/background-1920x1080.jpg", svg_doc(1920, 1080, bg_mark, bg=INK), 1920, 1080)

# ================================================================= SAMSUNG TIZEN
sam = svg_doc(512, 423, stacked(PAPER, GREEN, PAPER, 256, 211.5, 300), bg=INK)
save_png("samsung-tizen/icon-512x423.png", sam, 512, 423, opaque=True)
logo_body, _ = lockup(PAPER, GREEN, PAPER, 960, 540, 900)
save_png("samsung-tizen/logo-1920x1080.png", svg_doc(1920, 1080, logo_body), 1920, 1080)
save_png("samsung-tizen/background-1920x1080.png", svg_doc(1920, 1080, "", bg=INK), 1920, 1080, opaque=True)
save_png("samsung-tizen/icon-512.png", app_icon_svg(512, radius_ratio=0.18), 512, 512)
save_png("samsung-tizen/icon-117.png", app_icon_svg(117, radius_ratio=0.18), 117, 117)

# ================================================================= LG WEBOS
save_png("lg-webos/icon_80x80.png", app_icon_svg(80, radius_ratio=0.18), 80, 80)
save_png("lg-webos/largeIcon_130x130.png", app_icon_svg(130, radius_ratio=0.18), 130, 130)
save_png("lg-webos/icon_400x400.png", app_icon_svg(400), 400, 400, opaque=True)
splash_body, _ = lockup(PAPER, GREEN, PAPER, 960, 540, 640)
save_png("lg-webos/splash_1920x1080.png", svg_doc(1920, 1080, splash_body, bg=INK), 1920, 1080, opaque=True)
write("lg-webos/appinfo-snippet.json", json.dumps({
    "title": "couchtab",
    "icon": "icon_80x80.png",
    "largeIcon": "largeIcon_130x130.png",
    "splashBackground": "splash_1920x1080.png",
    "bgColor": INK,
    "iconColor": INK,
}, indent=2) + "\n")

# ================================================================= WEB / PWA
write("web/favicon.svg", app_icon_svg(64, radius_ratio=0.22))
ico_imgs = [render(app_icon_svg(s, radius_ratio=0.22), s, s) for s in (16, 32, 48)]
ico_imgs[-1].save(path("web", "favicon.ico"), format="ICO", sizes=[(16, 16), (32, 32), (48, 48)],
                  append_images=ico_imgs[:-1])
save_png("web/apple-touch-icon.png", app_icon_svg(180), 180, 180, opaque=True)
save_png("web/icon-192.png", app_icon_svg(192, radius_ratio=0.22), 192, 192)
save_png("web/icon-512.png", app_icon_svg(512, radius_ratio=0.22), 512, 512)
save_png("web/icon-maskable-512.png", app_icon_svg(512, mark_ratio=0.52), 512, 512, opaque=True)
write("web/site.webmanifest", json.dumps({
    "name": "couchtab",
    "short_name": "couchtab",
    "icons": [
        {"src": "/icon-192.png", "sizes": "192x192", "type": "image/png"},
        {"src": "/icon-512.png", "sizes": "512x512", "type": "image/png"},
        {"src": "/icon-maskable-512.png", "sizes": "512x512", "type": "image/png", "purpose": "maskable"},
    ],
    "theme_color": INK,
    "background_color": INK,
    "display": "fullscreen",
}, indent=2) + "\n")
write("web/head-snippet.html",
      '<link rel="icon" href="/favicon.ico" sizes="48x48">\n'
      '<link rel="icon" href="/favicon.svg" type="image/svg+xml">\n'
      '<link rel="apple-touch-icon" href="/apple-touch-icon.png">\n'
      '<link rel="manifest" href="/site.webmanifest">\n'
      f'<meta name="theme-color" content="{INK}">\n')

# ================================================================= PNG logos
import re


def export_png(src, rel, w):
    svg = masters[src]
    W, H = map(float, re.search(r'width="([\d.]+)" height="([\d.]+)"', svg).groups())
    save_png(rel, svg, w, int(round(w * H / W)))


export_png("svg/couchtab-logo-on-dark.svg", "png/couchtab-logo-on-dark-1200.png", 1200)
export_png("svg/couchtab-logo-on-light.svg", "png/couchtab-logo-on-light-1200.png", 1200)
export_png("svg/couchtab-mark-on-dark.svg", "png/couchtab-mark-on-dark-512.png", 512)
export_png("svg/couchtab-mark-on-light.svg", "png/couchtab-mark-on-light-512.png", 512)
export_png("svg/couchtab-logo-stacked-on-dark.svg", "png/couchtab-logo-stacked-on-dark-800.png", 800)

print("done")
