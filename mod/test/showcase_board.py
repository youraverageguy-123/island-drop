# Turns showcase.exe's PNGs into README pictures, in the style of the original README's previews (the island on a
# slate gradient with a soft shadow):  python showcase_board.py <shots dir> <out dir>
#   <out dir>/<name>.png      one feature each
#   <out dir>/board-*.png     several shots of one feature, side by side
import os
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

shots, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
TOP, BOTTOM = (58, 67, 83), (36, 42, 55)


def load(name):
    img = Image.open(os.path.join(shots, name + '.png')).convert('RGBA')
    return img.crop(img.getchannel('A').point(lambda a: 255 if a > 8 else 0).getbbox())


def backdrop(w, h):
    bg = Image.new('RGBA', (w, h))
    px = bg.load()
    for y in range(h):
        for x in range(w):
            t = min(1.0, (x / w) * 0.45 + (y / h) * 0.75)
            px[x, y] = tuple(int(a + (b - a) * t) for a, b in zip(TOP, BOTTOM)) + (255,)
    return bg


def place(bg, card, x, y):
    shadow = Image.new('RGBA', bg.size, (0, 0, 0, 0))
    r = min(card.height // 2, 90)
    ImageDraw.Draw(shadow).rounded_rectangle([x + 8, y + 18, x + card.width - 8, y + card.height + 14], r, fill=(0, 0, 0, 120))
    bg = Image.alpha_composite(bg, shadow.filter(ImageFilter.GaussianBlur(22)))
    bg.alpha_composite(card, (x, y))
    return bg


def font(size, bold=False):
    for f in (['seguisb.ttf', 'segoeuib.ttf'] if bold else ['segoeui.ttf']):
        try:
            return ImageFont.truetype(f'C:/Windows/Fonts/{f}', size)
        except OSError:
            pass
    return ImageFont.load_default()


def single(name, shot, pad_x=None, pad_y=None):
    card = load(shot)
    pill = card.height < 200
    px = pad_x if pad_x is not None else (220 if pill else 40)
    py = pad_y if pad_y is not None else (170 if pill else 47)
    bg = backdrop(card.width + 2 * px, card.height + 2 * py)
    bg = place(bg, card, px, py)
    bg.convert('RGB').save(os.path.join(out, name + '.png'), optimize=True)
    print(name, bg.size)


def board(name, rows, caption=None, gap=56, pad=70):
    """rows: lists of (shot, label). Each row is centred; labels sit under their card."""
    loaded = [[(load(s), label) for s, label in row] for row in rows]
    label_h = 44 if any(l for row in rows for _, l in row) else 0
    widths = [sum(c.width for c, _ in row) + gap * (len(row) - 1) for row in loaded]
    heights = [max(c.height for c, _ in row) + label_h for row in loaded]
    head = 96 if caption else 0
    W = max(widths) + 2 * pad
    H = head + sum(heights) + gap * (len(loaded) - 1) + 2 * pad
    bg = backdrop(W, H)
    d = ImageDraw.Draw(bg)
    if caption:
        d.text((pad, pad - 10), caption, font=font(46, True), fill=(255, 255, 255))
    y = pad + head
    for row, rw, rh in zip(loaded, widths, heights):
        x = (W - rw) // 2
        for card, label in row:
            cy = y + (rh - label_h - card.height) // 2
            bg = place(bg, card, x, cy)
            if label:
                d = ImageDraw.Draw(bg)
                f = font(26)
                tw = d.textlength(label, font=f)
                d.text((x + (card.width - tw) / 2, cy + card.height + 12), label, font=f, fill=(196, 208, 228))
            x += card.width + gap
        y += rh + gap
    bg.convert('RGB').save(os.path.join(out, name + '.png'), optimize=True)
    print(name, bg.size)


# One feature each (what the README tables show).
single('island-drop-received', 'pill-drop-received')
single('island-drop-sending', 'pill-drop-sending')
single('island-drop-pair', 'pair-qr', pad_x=260, pad_y=60)
single('clipboard-to-phone', 'pill-clipboard')
single('phone-battery', 'phone-battery')
single('bluetooth-pill', 'pill-bluetooth')
single('bluetooth-low', 'pill-bluetooth-low')
single('bluetooth-tab', 'bluetooth-tab')
single('galaxy-buds', 'buds')
single('galaxy-buds-eq', 'buds-eq')
single('mic-mute', 'pill-mic-muted')
single('weather-sky', 'weather')
single('air-quality', 'air-quality')
single('transfers', 'transfers')
single('clipboard-tab', 'clipboard-picked')
single('file-tray', 'filetray')
single('player', 'player')
single('lyrics-view', 'lyrics-view-words')
single('lyrics-tab', 'lyrics-tab')
single('lyrics-pill', 'pill-lyrics')

# Boards: a whole feature at a glance.
board('board-island-drop', [[('pill-drop-received', 'A file from the phone, ready to open'),
                             ('pill-drop-sending', 'Sending a file to the phone')],
                            [('pill-clipboard', 'Anything you copy: To phone'),
                             ('phone-battery', "The phone's battery on the clock")],
                            [('pair-qr', 'Pair once with a QR code')]],
      caption='Island Drop: your PC and your Android phone')
board('board-bluetooth', [[('pill-bluetooth', 'Connected, with each bud and the case'),
                           ('pill-bluetooth-low', 'Low battery, before it dies')],
                          [('bluetooth-tab', 'Every device and its battery'),
                           ('buds', 'Galaxy Buds: noise control and Find'),
                           ('buds-eq', '9-band equalizer from the buds')]],
      caption='Bluetooth devices and Galaxy Buds')
board('board-clipboard', [[('clipboard', 'Everything you copied today'),
                           ('clipboard-picked', 'Ctrl+click to pick, send to your phone'),
                           ('filetray', 'File Tray: send all, or the picked ones')]],
      caption='Clipboard tab and File Tray')
board('board-weather-transfers', [[('weather', 'A living sky with the next hours'),
                                   ('air-quality', 'Air quality, India AQI'),
                                   ('transfers', 'Downloads and copies, with ETA')]],
      caption='Weather, air quality and Transfers')
board('board-mic-mute', [[('pill-mic-muted', 'Ctrl+Alt+M mutes every microphone')]])
board('board-music', [[('player', 'The player, in the album\u2019s colours'),
                        ('lyrics-view-words', 'Full lyrics, word by word'),
                        ('lyrics-tab', 'The Lyrics tab')]],
      caption='Music and lyrics')
