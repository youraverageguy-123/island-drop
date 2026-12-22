# Pictures of the phone's island from what IslandMotionTest recorded:
#   ISLAND_FRAMES=<dir> gradle testDebugUnitTest --tests "*IslandMotionTest*"
#   python island_frames.py <dir>/<scene> <out.png> <frame,frame,...> [columns]
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

S, K = 2, 2                      # pixels per unit, and drawn this many times larger for smooth edges
W, H = 186, 226


def photo(w, h):                 # a stand-in picture: sky, sun, hills
    im = Image.new('RGB', (w, h))
    d = ImageDraw.Draw(im)
    for y in range(h):
        k = y / h
        d.line((0, y, w, y), fill=(int(70 + 150 * k), int(120 + 40 * k), int(200 - 60 * k)))
    d.ellipse((w * .58, h * .2, w * .74, h * .2 + w * .16), fill=(255, 240, 200))
    d.polygon([(0, h * .7), (w * .3, h * .5), (w * .6, h * .72), (w, h * .55), (w, h), (0, h)], fill=(70, 80, 100))
    return im


def font(size, bold):
    return ImageFont.truetype('C:/Windows/Fonts/' + ('seguisb.ttf' if bold else 'segoeui.ttf'), max(1, round(size)))


def frame(path):
    u = S * K
    im = Image.new('RGB', (W * u, H * u), (92, 112, 150))
    ImageDraw.Draw(im).text((14 * u, 13 * u), '9:41', fill=(255, 255, 255), font=font(8 * u, True), anchor='lm')
    clip = None

    def put(box, rad, colour, alpha, pic=None, outline=0):
        nonlocal im
        mask = Image.new('L', im.size, 0)
        d = ImageDraw.Draw(mask)
        b = [v * u for v in box]
        if b[2] - b[0] < 1 or b[3] - b[1] < 1:
            return
        a = int(255 * min(1, max(0, alpha)))
        if outline:
            d.rounded_rectangle(b, rad * u, outline=a, width=max(1, round(outline * u)))
        else:
            d.rounded_rectangle(b, rad * u, fill=a)
        if clip is not None:
            mask = Image.composite(mask, Image.new('L', im.size, 0), clip)
        if pic is None:
            pic = Image.new('RGB', im.size, colour)
        im = Image.composite(pic, im, mask)

    for line in Path(path).read_text(encoding='utf-8').splitlines():
        op, *v = line.split('|')
        if op == 'end':
            clip = None
            continue
        if op == 'text':
            s, (x, y, size, argb, alpha) = v[0], map(float, v[1:6])
            f = font(size * u, v[6] == 'true')
            room = float(v[8]) * u
            if f.getlength(s) > room:
                n = len(s)
                while n > 2 and f.getlength(s[:(n + 1) // 2] + '\u2026' + s[-(n // 2):]) > room:
                    n -= 1
                s = s[:(n + 1) // 2] + '\u2026' + s[-(n // 2):]
            mask = Image.new('L', im.size, 0)
            ImageDraw.Draw(mask).text((x * u, y * u), s, fill=int(255 * alpha), font=f, anchor='mm' if v[7] == '0' else 'lm')
            if clip is not None:
                mask = Image.composite(mask, Image.new('L', im.size, 0), clip)
            c = int(argb) & 0xFFFFFF
            im = Image.composite(Image.new('RGB', im.size, (c >> 16, c >> 8 & 255, c & 255)), im, mask)
            continue
        n = [float(x) for x in v]
        if op == 'clip':
            clip = Image.new('L', im.size, 0)
            ImageDraw.Draw(clip).rounded_rectangle([x * u for x in n[:4]], n[4] * u, fill=255)
        elif op in ('fill', 'rim'):
            c = int(n[5]) & 0xFFFFFF
            put(n[:4], n[4], (c >> 16, c >> 8 & 255, c & 255), n[6], outline=n[7] if op == 'rim' else 0)
        elif op == 'pic':
            l, t, r, b = n[:4]
            side = max(1, round(max(r - l, b - t) * u))
            pic = Image.new('RGB', im.size)
            pic.paste(photo(side, side), (round((l + r) / 2 * u - side / 2), round((t + b) / 2 * u - side / 2)))
            put(n[:4], n[4], None, n[5] * (1 if n[6] >= 1 else 0.22), pic)
            if 0 < n[6] < 1:
                full, clip = clip, Image.composite(clip, Image.new('L', im.size, 0), _below(im.size, (b - (b - t) * n[6]) * u))
                put(n[:4], n[4], None, n[5], pic)
                clip = full
        elif op == 'line':
            x1, y1, x2, y2, width, argb, alpha = n
            c, o = int(argb) & 0xFFFFFF, width / 2
            mask = Image.new('L', im.size, 0)
            d = ImageDraw.Draw(mask)
            d.line([x1 * u, y1 * u, x2 * u, y2 * u], fill=int(255 * alpha), width=round(width * u))
            for x, y in ((x1, y1), (x2, y2)):
                d.ellipse([(x - o) * u, (y - o) * u, (x + o) * u, (y + o) * u], fill=int(255 * alpha))
            im = Image.composite(Image.new('RGB', im.size, (c >> 16, c >> 8 & 255, c & 255)), im, mask)
        elif op == 'ring':
            cx, cy, rad, width, part, argb, alpha = n
            for share, c, a in ((1, 0xFFFFFF, 0.18 * alpha), (part, int(argb) & 0xFFFFFF, alpha)):
                mask = Image.new('L', im.size, 0)
                o = rad + width / 2
                ImageDraw.Draw(mask).arc([(cx - o) * u, (cy - o) * u, (cx + o) * u, (cy + o) * u], -90, -90 + 360 * share, fill=int(255 * a), width=round(width * u))
                im = Image.composite(Image.new('RGB', im.size, (c >> 16, c >> 8 & 255, c & 255)), im, mask)
    d = ImageDraw.Draw(im)                                       # the real camera, which hides what is under it
    d.ellipse([(93 - 4) * u, 9 * u, (93 + 4) * u, 17 * u], fill=(24, 28, 44))
    return im.resize((W * S, H * S), Image.LANCZOS)


def _below(size, y):
    m = Image.new('L', size, 0)
    ImageDraw.Draw(m).rectangle([0, y, size[0], size[1]], fill=255)
    return m


if __name__ == '__main__':
    src, out, picks = Path(sys.argv[1]), sys.argv[2], [int(x) for x in sys.argv[3].split(',')]
    cols = int(sys.argv[4]) if len(sys.argv) > 4 else len(picks)
    ims = [frame(src / f'{i:04d}.txt') for i in picks]
    sheet = Image.new('RGB', (cols * (W * S + 6), -(-len(ims) // cols) * (H * S + 6)))
    for j, one in enumerate(ims):
        sheet.paste(one, (j % cols * (W * S + 6), j // cols * (H * S + 6)))
    sheet.save(out)
