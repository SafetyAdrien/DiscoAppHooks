"""Liquid Glass render of the "Calques" icon, after liquid-glass.ybouane.com:
clear glass (no frost) that refracts what is behind it, strongest at the
bevelled rim, with chromatic aberration, Fresnel, a light rim and a soft
drop shadow. Each pane refracts the panes already drawn below it."""
import sys
import numpy as np
from PIL import Image, ImageFilter

OUT = sys.argv[1] if len(sys.argv) > 1 else "glass.png"
VARIANT = sys.argv[2] if len(sys.argv) > 2 else "blurple"
# "full": the whole 108-unit adaptive layer, unmasked (Android masks it)
FULL = len(sys.argv) > 3 and sys.argv[3] == "full"
N = int(sys.argv[4]) if len(sys.argv) > 4 else 1024
ORIGIN, SPAN = (0, 108) if FULL else (18, 72)
U = N / SPAN             # px per unit

ys, xs = np.mgrid[0:N, 0:N].astype(np.float32)
X = ORIGIN + (xs + 0.5) / U
Y = ORIGIN + (ys + 0.5) / U


def hexrgb(h):
    h = h.lstrip("#")
    return np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], np.float32) / 255


# ── background: solid blurple; a few soft blurple tones give the glass
# something to bend (a perfectly flat colour shows no refraction)
bg = np.ones((N, N, 3), np.float32) * hexrgb("#5865F2")
if VARIANT == "blurple":
    def blob(cx, cy, r, col, a):
        d = np.sqrt((X - cx) ** 2 + (Y - cy) ** 2)
        w = np.clip(1 - d / r, 0, 1) ** 2 * a
        return w[..., None], hexrgb(col)
    for cx, cy, r, col, a in [(28, 26, 40, "#A3AAFF", .75), (84, 84, 42, "#2F37A8", .75), (82, 28, 22, "#8C95FF", .55), (26, 84, 20, "#3E47C0", .5)]:
        w, c = blob(cx, cy, r, col, a)
        bg = bg * (1 - w) + c * w


def rhombus(cx, cy, a, b):
    """signed distance inside (units, >0 inside) and inward unit normal."""
    dx, dy = X - cx, Y - cy
    norm = np.sqrt(1 / a ** 2 + 1 / b ** 2)
    s = np.abs(dx) / a + np.abs(dy) / b
    d = (1 - s) / norm
    nx = -np.sign(dx) / a / norm
    ny = -np.sign(dy) / b / norm
    return d, nx, ny


def sample(img, sx, sy):
    """bilinear sample of img at unit coordinates."""
    px = np.clip((sx - ORIGIN) * U - 0.5, 0, N - 1.001)
    py = np.clip((sy - ORIGIN) * U - 0.5, 0, N - 1.001)
    x0, y0 = np.floor(px).astype(int), np.floor(py).astype(int)
    fx, fy = (px - x0)[..., None], (py - y0)[..., None]
    a = img[y0, x0]; b = img[y0, x0 + 1]; c = img[y0 + 1, x0]; d = img[y0 + 1, x0 + 1]
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy


def blur(mask, radius_units):
    im = Image.fromarray((np.clip(mask, 0, 1) * 255).astype(np.uint8))
    return np.asarray(im.filter(ImageFilter.GaussianBlur(radius_units * U)), np.float32) / 255


REFRACTION = 0.69 * 5.0     # units of displacement at full slope
CHROMA = 0.05
BEVEL = 4.2                 # bevel depth (units)
LIGHT = np.array([-0.55, -0.83])   # light from the top left


def pane(canvas, cy, hole=False):
    d, nx, ny = rhombus(54, cy, 16, 9)
    if hole:  # the cut-out diamond of the top pane: glass rim around it too
        di, ix, iy = rhombus(54, cy, 6, 3.4)
        di = -di  # distance outside the inner diamond
        use_inner = di < d
        d = np.where(use_inner, di, d)
        nx = np.where(use_inner, -ix, nx)
        ny = np.where(use_inner, -iy, ny)
    cover = np.clip(d * U + 0.5, 0, 1)          # anti-aliased coverage

    # drop shadow (opacity .30, small spread, 1 px down → scaled)
    sh = blur(np.roll(cover, int(1.2 * U), axis=0), 1.4) * 0.38
    canvas = canvas * (1 - sh[..., None]) + hexrgb("#141858") * sh[..., None]

    # bevel: circular profile over BEVEL units from the rim
    t = np.clip(d / BEVEL, 1e-3, 1)
    slope = np.clip((1 - t) / np.sqrt(1 - (1 - t) ** 2 + 1e-4), 0, 5) / 5   # 0 flat … 1 at the rim
    # refraction: the rim pulls in what lies beyond the edge
    k = REFRACTION * slope
    out = np.empty_like(canvas)
    for ch, f in enumerate((1 + CHROMA * 4, 1.0, 1 - CHROMA * 4)):
        s = sample(canvas, X - nx * k * f, Y - ny * k * f)
        out[..., ch] = s[..., ch]
    # glass catches a little light, Fresnel brightens grazing angles
    fres = (slope ** 1.4) * 0.55
    out = out * 1.06 + 0.08
    out = out + (1 - out) * fres[..., None]
    # rim light: thin inner stroke, brighter where the edge faces the light
    facing = np.clip(-(nx * LIGHT[0] + ny * LIGHT[1]), 0, 1)
    rim = np.exp(-np.clip(d, 0, None) / 0.28) * (0.25 + 0.75 * facing) * 0.95
    back = np.exp(-np.clip(d, 0, None) / 0.5) * np.clip(nx * LIGHT[0] + ny * LIGHT[1], 0, 1) * 0.25
    out = out + (1 - out) * (rim + back)[..., None]
    # multi-light specular (Blinn-Phong) on the bevel: bright glints
    sr = np.clip((1 - t) / np.sqrt(1 - (1 - t) ** 2 + 1e-4), 0, 6)
    n3 = np.dstack([-nx * sr, -ny * sr, np.ones_like(sr)])
    n3 /= np.linalg.norm(n3, axis=2, keepdims=True)
    spec = np.zeros_like(sr)
    for L, power, amount in [((-0.45, -0.65, 0.62), 60, 1.0), ((0.5, 0.6, 0.62), 40, 0.35)]:
        Lv = np.array(L) / np.linalg.norm(L)
        H = Lv + np.array([0, 0, 1.0]); H /= np.linalg.norm(H)
        spec += np.clip(n3 @ H, 0, 1) ** power * amount
    out = out + (1 - out) * np.clip(spec, 0, 1)[..., None]
    out = np.clip(out, 0, 1)
    return canvas * (1 - cover[..., None]) + out * cover[..., None]


canvas = bg.copy()
for cy, hole in [(62, False), (55, False), (48, True)]:
    canvas = pane(canvas, cy, hole)

# icon mask (Android rounded square, as in the other renders)
mx = np.clip(np.abs(X - 54) - (36 - 22), 0, None)
my = np.clip(np.abs(Y - 54) - (36 - 22), 0, None)
dm = 22 - np.sqrt(mx ** 2 + my ** 2)
alpha = np.ones_like(dm) if FULL else np.clip(dm * U + 0.5, 0, 1)
rgba = np.dstack([np.clip(canvas, 0, 1), alpha])
Image.fromarray((rgba * 255).astype(np.uint8), "RGBA").save(OUT)
print("saved", OUT)
