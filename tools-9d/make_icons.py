# -*- coding: utf-8 -*-
"""Tao icon 9D Mobile (chu "9D" vang tren nen do sam).

Chay: python make_icons.py  (can Pillow). Ghi de cac file icon trong app/src/main/res.
"""
import os
from PIL import Image, ImageDraw, ImageFont, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, '..', 'app', 'src', 'main', 'res')
FONT = r'C:\Windows\Fonts\georgiab.ttf'
FONT_UI = r'C:\Windows\Fonts\segoeuib.ttf'

RED = (0x8E, 0x1B, 0x1B)
RED_DARK = (0x5A, 0x0E, 0x0E)
RED_LIGHT = (0xB8, 0x2A, 0x24)
GOLD_HI = (0xF8, 0xE0, 0x8E)
GOLD = (0xD9, 0xA4, 0x41)
GOLD_LO = (0x9A, 0x66, 0x1C)
BG = (0x16, 0x0C, 0x0A)
OUTLINE = (0x3A, 0x12, 0x08)


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def gold_gradient(w, h):
    g = Image.new('RGBA', (w, h))
    px = g.load()
    for y in range(h):
        t = y / max(1, h - 1)
        c = lerp(GOLD_HI, GOLD, t / 0.55) if t < 0.55 else lerp(GOLD, GOLD_LO, (t - 0.55) / 0.45)
        for x in range(w):
            px[x, y] = c + (255,)
    return g


def radial(size, inner, outer):
    w, h = size
    im = Image.new('RGBA', size)
    px = im.load()
    cx, cy = w / 2, h * 0.42
    maxd = (max(w, h) * 0.75)
    for y in range(h):
        for x in range(w):
            d = ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5 / maxd
            px[x, y] = lerp(inner, outer, min(1.0, d)) + (255,)
    return im


def draw_9d(canvas, box, text='9D'):
    """Ve chu vang co vien toi, can giua trong box (x0,y0,x1,y1)."""
    x0, y0, x1, y1 = box
    bw, bh = x1 - x0, y1 - y0
    size = int(bh * 1.2)
    while size > 8:
        f = ImageFont.truetype(FONT, size)
        l, t, r, b = f.getbbox(text)
        if r - l <= bw and b - t <= bh:
            break
        size -= 4
    l, t, r, b = f.getbbox(text)
    tw, th = r - l, b - t
    ox = x0 + (bw - tw) // 2 - l
    oy = y0 + (bh - th) // 2 - t
    stroke = max(2, size // 22)

    # bong do
    shadow = Image.new('L', canvas.size, 0)
    ImageDraw.Draw(shadow).text((ox + stroke, oy + stroke * 2), text, font=f, fill=200,
                                stroke_width=stroke * 2, stroke_fill=200)
    shadow = shadow.filter(ImageFilter.GaussianBlur(stroke * 1.5))
    canvas.paste(Image.new('RGBA', canvas.size, (0, 0, 0, 255)), (0, 0), shadow)

    # vien toi
    outline = Image.new('L', canvas.size, 0)
    ImageDraw.Draw(outline).text((ox, oy), text, font=f, fill=255, stroke_width=stroke, stroke_fill=255)
    canvas.paste(Image.new('RGBA', canvas.size, OUTLINE + (255,)), (0, 0), outline)

    # chu vang gradient
    mask = Image.new('L', canvas.size, 0)
    ImageDraw.Draw(mask).text((ox, oy), text, font=f, fill=255)
    grad = Image.new('RGBA', canvas.size, (0, 0, 0, 0))
    grad.paste(gold_gradient(tw + 2, th + 2), (ox + l - 1, oy + t - 1))
    canvas.paste(grad, (0, 0), mask)


def ring(canvas, box, width, color):
    ImageDraw.Draw(canvas).ellipse(box, outline=color + (255,), width=width)


def make_legacy(n=1024):
    """Icon tron cho may cu (Android < 8)."""
    im = Image.new('RGBA', (n, n), (0, 0, 0, 0))
    disc = radial((n, n), RED_LIGHT, RED_DARK)
    mask = Image.new('L', (n, n), 0)
    m = int(n * 0.04)
    ImageDraw.Draw(mask).ellipse((m, m, n - m, n - m), fill=255)
    im.paste(disc, (0, 0), mask)
    ring(im, (m, m, n - m, n - m), int(n * 0.035), GOLD)
    r2 = int(n * 0.11)
    ring(im, (r2, r2, n - r2, n - r2), max(2, int(n * 0.008)), GOLD_LO)
    draw_9d(im, (int(n * 0.2), int(n * 0.26), int(n * 0.8), int(n * 0.74)))
    return im


def make_foreground(n=1024):
    """Lop truoc cua icon thich ung (108dp, vung an toan 66dp o giua)."""
    im = Image.new('RGBA', (n, n), (0, 0, 0, 0))
    s = n * 66 / 108
    m = (n - s) / 2
    ring(im, (int(m + s * 0.02), int(m + s * 0.02), int(n - m - s * 0.02), int(n - m - s * 0.02)),
         int(s * 0.04), GOLD)
    draw_9d(im, (int(m + s * 0.17), int(m + s * 0.22), int(n - m - s * 0.17), int(n - m - s * 0.22)))
    return im


def make_banner(w=1280, h=720):
    im = Image.new('RGBA', (w, h))
    px = im.load()
    for x in range(w):
        c = lerp(RED, BG, min(1.0, x / (w * 0.9)))
        for y in range(h):
            px[x, y] = c + (255,)
    d = ImageDraw.Draw(im)
    d.rectangle((0, 0, w - 1, h - 1), outline=GOLD + (255,), width=int(h * 0.02))
    draw_9d(im, (int(w * 0.04), int(h * 0.18), int(w * 0.36), int(h * 0.82)))
    f1 = ImageFont.truetype(FONT, int(h * 0.16))
    f2 = ImageFont.truetype(FONT_UI, int(h * 0.085))
    d.text((int(w * 0.40), int(h * 0.28)), '9D Mobile', font=f1, fill=GOLD_HI + (255,),
           stroke_width=int(h * 0.008), stroke_fill=OUTLINE + (255,))
    d.text((int(w * 0.41), int(h * 0.56)), 'Cửu Long Tranh Bá', font=f2, fill=(0xEE, 0xE4, 0xD0, 255))
    return im


def save(im, rel, size):
    path = os.path.join(RES, rel)
    im.resize(size, Image.LANCZOS).save(path, optimize=True)
    print('ghi', rel, size)


def main():
    legacy = make_legacy()
    fg = make_foreground()
    dens = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}
    for d, k in dens.items():
        save(legacy, 'mipmap-%s/ic_launcher.png' % d, (int(48 * k),) * 2)
        save(fg, 'mipmap-%s/ic_launcher_foreground.png' % d, (int(108 * k),) * 2)
    save(legacy, 'drawable/app_icon.png', (96, 96))
    save(make_banner(), 'drawable-xhdpi/atv_banner.png', (320, 180))


if __name__ == '__main__':
    main()
