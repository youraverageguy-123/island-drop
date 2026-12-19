# README GIFs, from frames the mod drew itself (the real-* scenes of mockups.cpp and qol_mockups.cpp, see build-mockups.mjs):
#   python readme_gifs.py <frames dir> <out dir> [--mock <dir with qol-swipe and qol-edge>] [name ...]
# The touchpad beside the two gesture GIFs is an illustration (from the mockup frames); the island is the mod's.
import os
import sys
from concurrent.futures import ProcessPoolExecutor
from PIL import Image
from mockup_gif import bbox, compose, frames, save_gif

GIFS = {  # README name: (scene, width)
    'song-map': ('real-song-map', 720),
    'chorus-bloom': ('real-chorus-breath', 720),
    'performing-lyrics': ('real-performing-lyrics', 720),
    'liquid-island': ('real-liquid', 560),
    'song-peek': ('real-qol-peek', 720),
    'song-swipe': ('real-qol-swipe', 900),
    'edge-slides': ('real-qol-edge', 900),
    'sound-tab': ('real-qol-mixer', 720),
    'app-outputs': ('real-qol-route', 720),
    'smart-audio': ('real-qol-smart-audio', 720),
    'quick-settings': ('real-qol-quick-all', 720),
    'notifications': ('real-qol-notify', 720),
    'away-card': ('real-qol-away', 720),
    'lock-awake-internet': ('real-qol-helpers', 900),
    'continue-on-phone': ('real-qol-phone', 900),
}
TOUCHPAD_X = 1000  # the island ends left of this, the mockups' touchpad starts right of it


def make(job):
    name, src, dst, mock = job
    scene, width = GIFS[name]
    imgs = frames(os.path.join(src, scene))
    pad = os.path.join(mock or '', scene.replace('real-', ''))
    if name in ('song-swipe', 'edge-slides') and mock:
        out = []
        for im, m in zip(imgs, frames(pad), strict=True):
            right = m.crop((TOUCHPAD_X, 0, m.width, m.height))
            im.paste(right, (TOUCHPAD_X, 0))
            out.append(im)
        imgs = out
    seq = compose(imgs, bbox(imgs, 44), None, width)
    save_gif(seq, os.path.join(dst, name + '.gif'))


if __name__ == '__main__':
    args = sys.argv[1:]
    mock = None
    if '--mock' in args:
        i = args.index('--mock')
        mock = args[i + 1]
        del args[i:i + 2]
    src, dst = args[0], args[1]
    os.makedirs(dst, exist_ok=True)
    with ProcessPoolExecutor(max_workers=6) as pool:
        list(pool.map(make, [(n, src, dst, mock) for n in (args[2:] or GIFS)]))
