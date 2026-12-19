# Turns mockups.exe's frames into GIFs on a desktop-like backdrop:  python mockup_gif.py <mock dir> <out dir> [name ...]
#   <name>.gif for each frame folder; "beat" stacks beat-today over beat-locked with labels.
#   --still N  also writes <name>-NNNN.png of frame N, for a quick look.
import os
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

TOP, BOTTOM = (58, 67, 83), (30, 35, 46)


def font(size, bold=False):
    for f in (['seguisb.ttf'] if bold else ['segoeui.ttf']):
        try:
            return ImageFont.truetype(os.path.join(os.environ.get('WINDIR', 'C:\\Windows'), 'Fonts', f), size)
        except OSError:
            pass
    return ImageFont.load_default()


def frames(folder):
    names = sorted(n for n in os.listdir(folder) if n.endswith('.png'))
    return [Image.open(os.path.join(folder, n)).convert('RGBA') for n in names]


def bbox(imgs, pad):
    box = None
    for im in imgs[::3]:
        b = im.getchannel('A').point(lambda a: 255 if a > 6 else 0).getbbox()
        if b:
            box = b if box is None else (min(box[0], b[0]), min(box[1], b[1]), max(box[2], b[2]), max(box[3], b[3]))
    w, h = imgs[0].size
    return (max(0, box[0] - pad), max(0, box[1] - pad), min(w, box[2] + pad), min(h, box[3] + pad))


def backdrop(w, h):
    bg = Image.new('RGB', (w, h))
    px = bg.load()
    for y in range(h):
        for x in range(w):
            t = min(1.0, (x / w) * 0.35 + (y / h) * 0.8)
            px[x, y] = tuple(int(a + (b - a) * t) for a, b in zip(TOP, BOTTOM))
    return bg


def compose(imgs, box, caption=None, width=None):
    if caption:
        need = int(font(16, True).getlength(caption)) + 48 - (box[2] - box[0])
        if need > 0:
            box = (box[0] - need // 2, box[1], box[2] + need - need // 2, box[3])
    cw, ch = box[2] - box[0], box[3] - box[1]
    capH = 44 if caption else 0
    bg = backdrop(cw, ch + capH)
    if caption:
        ImageDraw.Draw(bg).text((cw // 2, ch + capH // 2 - 4), caption, fill=(225, 230, 240), font=font(16, True), anchor='mm')
    out = []
    for im in imgs:
        f = bg.copy()
        tile = Image.new('RGBA', (cw, ch))
        src = im.crop((max(0, box[0]), box[1], min(im.width, box[2]), box[3]))
        tile.paste(src, (max(0, -box[0]), 0))
        f.paste(tile, (0, 0), tile)
        if width and width < f.width:
            f = f.resize((width, round(f.height * width / f.width)), Image.LANCZOS)
        out.append(f)
    return out


def save_gif(seq, path, fps=30):
    # One shared palette keeps the colours steady from frame to frame.
    # Small but meaningful colours (green dots, app icons) get swatches, or a long dark scene would grey them out.
    w, h, n = seq[0].width, seq[0].height, 10
    swatches = ['#30D158', '#1F8A3B', '#3B82F6', '#E5484D', '#1DB954', '#DB4437']
    sample = Image.new('RGB', (w, h * n + 60 * len(swatches)))
    for i in range(n):
        sample.paste(seq[i * (len(seq) - 1) // (n - 1)], (0, i * h))
    for i, c in enumerate(swatches):
        sample.paste(Image.new('RGB', (w, 60), c), (0, n * h + i * 60))
    pal = sample.quantize(colors=255, method=Image.Quantize.MEDIANCUT)
    q = [f.quantize(palette=pal, dither=Image.Dither.NONE) for f in seq]
    q[0].save(path, save_all=True, append_images=q[1:], duration=round(1000 / fps), loop=0, optimize=True)
    print('wrote', path, f'{os.path.getsize(path) / 1e6:.1f} MB')


CAPTIONS = {
    'song-map': 'Song Map: the bar shows verse, chorus and bridge, and "\u2192 Chorus" jumps there',
    'chorus-breath': 'The island holds its breath before the chorus, then blooms on the first word',
    'performing-lyrics': 'Lyrics that perform: loud words get heavier, held notes stretch, ad-libs float away',
    'liquid': 'Liquid island: a download splits off and merges back; edge lights say "arrived" and "charging"',
}
# The built features, recorded from the mod's own drawing code.
for _k in list(CAPTIONS):
    CAPTIONS['real-' + _k] = 'Built \u2014 ' + CAPTIONS[_k]
CAPTIONS['real-stress'] = 'Built \u2014 real lines: long ones pan, belted words go to capitals, held notes spread, ad-libs drip off'
CAPTIONS['real-liquid-taskbar'] = 'Built \u2014 a browser download while music plays: the droplet, not a takeover'
# The 1.5 round (qol_mockups.cpp). Anything approximate is named in the caption.
CAPTIONS.update({
    'qol-tabs': 'Tab strip: bigger dots, names on hover, click to jump; the page name shows after scrolling',
    'qol-notify': 'Notifications: a queue, Copy code for login codes, click opens the app (not the exact chat) \u00b7 icons are placeholders',
    'qol-peek': 'Song change: the pill shows the new song for 2.5 s; a two-finger swipe on it skips',
    'qol-mixer': 'Sound tab: pick the output, set each app\u2019s volume with its live level, mute \u00b7 icons are placeholders',
    'qol-route': 'One click sends an app to the other output; the main switch works as before · lower cards only explain the GIF',
    'qol-route-three': 'Three or more outputs: click the app’s button, then pick one · lower cards only explain the GIF',
    'qol-swipe': 'Two-finger swipe now works with the island open, on every page \u00b7 the touchpad is only for the GIF',
    'qol-edge': 'Pointer on the island, one finger on the touchpad\u2019s edge: left = brightness, right = volume of the whole PC',
    'qol-helpers': 'Pause on lock \u00b7 Keep awake \u00b7 Internet lost / back online',
    'qol-quick': 'Right-click: Quick settings (Shift+right-click keeps the old menu) \u00b7 the theme and transparency really change',
    'qol-quick-all': 'Quick settings, scrollable: the whole old menu as pictures \u00b7 example values, AI listening sped up',
    'qol-smart-audio': 'Smart audio: music steps aside for a video and comes back; a call gets its own pill \u00b7 icons are placeholders',
    'qol-away': 'While you were away: one card after you sign back in (nothing shows on the lock screen) \u00b7 icons are placeholders',
    'qol-phone': 'Continue on phone (Spotify): one tap, or on lock if you turn it on \u00b7 needs Island Drop and one more Spotify permission',
})
# Before/after pairs: one GIF, today on top.
PAIRS = {
    'qol-hover': ('qol-hover-today', 'qol-hover-new', 'Today: brushing past on the way to a tab opens the island over it',
                  'Hover intent: it swells as you pass, opens after a 200 ms rest, waits 300 ms before closing'),
}
MAX_W = {'qol-': 960, 'compare-qol-': 960}
# Approved mockup over the built feature (recorded from the mod's own drawing code), to check they match.
COMPARE = {'compare-' + k: (k, 'real-' + k, 'Approved mockup', 'Built: drawn by the mod itself (same timing)')
           for k in ('qol-notify', 'qol-peek', 'qol-mixer', 'qol-route', 'qol-route-three', 'qol-swipe', 'qol-edge', 'qol-helpers', 'qol-quick', 'qol-quick-all', 'qol-smart-audio', 'qol-away', 'qol-phone')}


if __name__ == '__main__':
    args = sys.argv[1:]
    still = None
    if '--still' in args:
        i = args.index('--still')
        still = int(args[i + 1])
        del args[i:i + 2]
    src, dst = args[0], args[1]
    names = args[2:] or sorted(os.listdir(src))
    os.makedirs(dst, exist_ok=True)
    for name in names:
        if name in ('beat', 'real-beat'):
            pre = 'real-' if name == 'real-beat' else ''
            a, b = frames(os.path.join(src, pre + 'beat-today')), frames(os.path.join(src, pre + 'beat-locked'))
            box = bbox(a + b, 46)
            ca = 'Today: the glow only reacts to loud bass, so quiet bars go flat'
            cb = 'Beat-locked: keeps time at 124 BPM, even through the quiet bars'
            need = int(font(16, True).getlength(max(ca, cb, key=len))) + 48 - (box[2] - box[0])
            if need > 0:
                box = (box[0] - need // 2, box[1], box[2] + need - need // 2, box[3])
            fa = compose(a, box, ca)
            fb = compose(b, box, cb)
            seq = []
            for x, y in zip(fa, fb):
                f = Image.new('RGB', (x.width, x.height + y.height))
                f.paste(x, (0, 0))
                f.paste(y, (0, x.height))
                seq.append(f)
            save_gif(seq, os.path.join(dst, name + '.gif'))
            continue
        if name.startswith('beat-') or name.startswith('real-beat-'):
            continue
        if name in PAIRS or name in COMPARE:
            na, nb, ca, cb = PAIRS[name] if name in PAIRS else COMPARE[name]
            a, b = frames(os.path.join(src, na)), frames(os.path.join(src, nb))
            box = bbox(a + b, 40)
            need = int(font(16, True).getlength(max(ca, cb, key=len))) + 48 - (box[2] - box[0])
            if need > 0:
                box = (box[0] - need // 2, box[1], box[2] + need - need // 2, box[3])
            fa, fb = compose(a, box, ca), compose(b, box, cb)
            seq = []
            for x, y in zip(fa, fb):
                f = Image.new('RGB', (x.width, x.height + y.height))
                f.paste(x, (0, 0))
                f.paste(y, (0, x.height))
                w = next((v for k, v in MAX_W.items() if name.startswith(k)), None)
                if w and w < f.width:
                    f = f.resize((w, round(f.height * w / f.width)), Image.LANCZOS)
                seq.append(f)
            save_gif(seq, os.path.join(dst, name + '.gif'))
            continue
        if any(name in (v[0], v[1]) for v in PAIRS.values()):
            continue
        imgs = frames(os.path.join(src, name))
        if not imgs:
            continue
        seq = compose(imgs, bbox(imgs, 60), CAPTIONS.get(name), next((v for k, v in MAX_W.items() if name.startswith(k)), None))
        if still is not None:
            seq[min(still, len(seq) - 1)].save(os.path.join(dst, f'{name}-{still:04d}.png'))
            continue
        save_gif(seq, os.path.join(dst, name + '.gif'))
