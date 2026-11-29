"""Writes the 18 "Calques" app icons as Android resources.

- flat icons: vector foreground + vector background (adaptive icon)
- effect icons (glass, paper, neumorphism, neon): WebP background layer at
  3 densities, transparent foreground
- every icon: monochrome layer (themed icons, Android 13+) and a legacy PNG
  (Android < 8) at xxxhdpi
"""
import os, subprocess, sys
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
RES = sys.argv[1]
os.makedirs(f"{RES}/mipmap-anydpi-v26", exist_ok=True)

def rh(y, w=16, h=9): return f"M54,{y-h}L{54+w},{y}L54,{y+h}L{54-w},{y}Z"
TOP, MID, BOT = 48, 55, 62

def hexrgb(h): h = h.lstrip('#'); return tuple(int(h[i:i+2], 16) for i in (0, 2, 4))
def mix(a, b, t):
    A, B = hexrgb(a), hexrgb(b)
    return '#%02X%02X%02X' % tuple(round(A[i]*t + B[i]*(1-t)) for i in range(3))

VEC = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
{body}</vector>
'''
def path(d, fill=None, alpha=None, stroke=None, width=None, salpha=None):
    a = f'    <path android:pathData="{d}"'
    a += f' android:fillColor="{fill}"' if fill else ' android:fillColor="#00000000"'
    if alpha is not None: a += f' android:fillAlpha="{alpha}"'
    if stroke: a += f' android:strokeColor="{stroke}" android:strokeWidth="{width}" android:strokeLineJoin="round" android:strokeLineCap="round"'
    if salpha is not None: a += f' android:strokeAlpha="{salpha}"'
    return a + ' />\n'

def write(name, text):
    with open(f"{RES}/{name}", "w") as f: f.write(text)

def flat_fg(bg, fg, cut=None):
    return (path(rh(BOT), mix(fg, bg, .3)) + path(rh(MID), mix(fg, bg, .6)) + path(rh(TOP), fg)
            + path(rh(TOP, 6, 3.4), cut or bg))

FLAT = {  # key: (background, foreground body)
    "default":        ("#5865F2", flat_fg("#5865F2", "#FFFFFF")),
    "fuchsia":        ("#C42B7E", flat_fg("#C42B7E", "#FFFFFF")),
    "vert":           ("#1E7A3E", flat_fg("#1E7A3E", "#FFFFFF")),
    "sombre_blurple": ("#1E1F22", flat_fg("#1E1F22", "#8C95FF")),
    "sombre_fuchsia": ("#1E1F22", flat_fg("#1E1F22", "#F47FBF")),
    "sombre_vert":    ("#1E1F22", flat_fg("#1E1F22", "#57F287")),
    "clair_blurple":  ("#FFFFFF", flat_fg("#FFFFFF", "#4752C4")),
    "clair_fuchsia":  ("#FFFFFF", flat_fg("#FFFFFF", "#B4246F")),
    "clair_vert":     ("#FFFFFF", flat_fg("#FFFFFF", "#1A6B37")),
    "contour": ("#5865F2",
        path("M38,62L54,71L70,62", stroke="#FFFFFF", width=2.6, salpha=.55)
        + path("M38,55L54,64L70,55", stroke="#FFFFFF", width=2.6, salpha=.8)
        + path(rh(TOP), stroke="#FFFFFF", width=2.6)),
    "duo": ("#5865F2", path(rh(BOT), "#EB459E") + path(rh(MID), "#F7A8D3") + path(rh(TOP), "#FFFFFF") + path(rh(TOP, 6, 3.4), "#5865F2")),
    "mono": ("#D7E3F7", path(rh(BOT), "#2D4A77", .35) + path(rh(MID), "#2D4A77", .65) + path(rh(TOP), "#2D4A77") + path(rh(TOP, 6, 3.4), "#D7E3F7")),
}
def iso(y, top, left, right, th=3):
    return (path(f"M38,{y}L54,{y+9}V{y+9+th}L38,{y+th}Z", left) + path(f"M70,{y}L54,{y+9}V{y+9+th}L70,{y+th}Z", right) + path(rh(y), top))
FLAT["iso"] = ("#5865F2", iso(60, '#C9CDFB', '#9AA1F5', '#B4B9F8') + iso(53, '#E4E6FD', '#B3B8F8', '#CDD1FB') + iso(46, '#FFFFFF', '#CDD1FB', '#E6E8FE'))

# effect icons: full-bleed raster backgrounds
RASTER = {"glass": "glass:blurple", "glass_uni": "glass:flat", "papier": "st-papier.svg", "neo": "st-neo.svg", "neon": "st-neon.svg"}
DENSITIES = {"xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

# legacy (Android < 8): masked previews already rendered for the page
LEGACY = {"default": "base.svg", "fuchsia": "c-fuchsia.svg", "vert": "c-vert.svg",
          "sombre_blurple": "s-blurple.svg", "sombre_fuchsia": "s-fuchsia.svg", "sombre_vert": "s-vert.svg",
          "clair_blurple": "l-blurple.svg", "clair_fuchsia": "l-fuchsia.svg", "clair_vert": "l-vert.svg",
          "contour": "st-ligne.svg", "iso": "st-iso.svg", "duo": "st-duo.svg", "mono": "st-mono.svg",
          "papier": "st-papier.svg", "neo": "st-neo.svg", "neon": "st-neon.svg", "glass": "lg.png", "glass_uni": "lg_flat.png"}

# monochrome layer shared by every icon
write("drawable/ic_app_mono_layer.xml", VEC.format(body=path(rh(BOT), "#FFFFFF", .35) + path(rh(MID), "#FFFFFF", .65)
      + f'    <path android:pathData="{rh(TOP)} {rh(TOP, 6, 3.4)}" android:fillColor="#FFFFFF" android:fillType="evenOdd" />\n'))

ADAPTIVE = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="{bg}" />
    <foreground android:drawable="{fg}" />
    <monochrome android:drawable="@drawable/ic_app_mono_layer" />
</adaptive-icon>
'''
for key, (bg, body) in FLAT.items():
    write(f"drawable/ic_app_{key}_bg.xml", VEC.format(body=path("M0,0h108v108h-108z", bg)))
    write(f"drawable/ic_app_{key}_fg.xml", VEC.format(body=body))
    write(f"mipmap-anydpi-v26/ic_app_{key}.xml", ADAPTIVE.format(bg=f"@drawable/ic_app_{key}_bg", fg=f"@drawable/ic_app_{key}_fg"))

for key, src in RASTER.items():
    for dpi, px in DENSITIES.items():
        os.makedirs(f"{RES}/mipmap-{dpi}", exist_ok=True)
        out = f"{RES}/mipmap-{dpi}/ic_app_{key}_bg.webp"
        tmp = f"{HERE}/_tmp_{key}_{dpi}.png"
        if src.startswith("glass:"):
            subprocess.run([sys.executable, f"{HERE}/glass.py", tmp, src.split(':')[1], "full", str(px)], check=True, capture_output=True)
        else:
            svg = open(f"{HERE}/{src}").read().replace('viewBox="18 18 72 72"', 'viewBox="0 0 108 108"').replace(' clip-path="url(#m)"', '')
            open(f"{HERE}/_tmp.svg", "w").write(svg)
            subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), f"{HERE}/_tmp.svg", "-o", tmp], check=True)
        Image.open(tmp).convert("RGB").save(out, "WEBP", quality=92, method=6)
        os.remove(tmp)
    write(f"mipmap-anydpi-v26/ic_app_{key}.xml", ADAPTIVE.format(bg=f"@mipmap/ic_app_{key}_bg", fg="@android:color/transparent"))

os.makedirs(f"{RES}/mipmap-xxxhdpi", exist_ok=True)
for key, src in LEGACY.items():
    out = f"{RES}/mipmap-xxxhdpi/ic_app_{key}.png"
    if src.endswith(".png"):
        Image.open(f"{HERE}/{src}").resize((192, 192), Image.LANCZOS).save(out, optimize=True)
    else:
        subprocess.run(["rsvg-convert", "-w", "192", "-h", "192", f"{HERE}/{src}", "-o", out], check=True)
print("icons:", len(FLAT) + len(RASTER))
