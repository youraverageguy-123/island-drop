"""Lines up sync_probe's voice frames with the song's lyrics from LRCLIB.

python sync_probe_analyze.py [title] [artist]
Prints the shift (ms) that fits best: + means the lyrics should show EARLIER than the island's clock
puts them (the island is late), - means later.
"""
import csv
import json
import math
import sys
import urllib.parse
import urllib.request

frames = []
for row in csv.reader(open("build/probe_voice.csv", encoding="utf-8")):
    t, pos, v, playing = float(row[0]), float(row[1]), float(row[2]), row[3] == "1"
    if playing and pos >= 0 and v > -999:
        frames.append((pos, v))
readings = list(csv.reader(open("build/probe_readings.csv", encoding="utf-8-sig")))
title = sys.argv[1] if len(sys.argv) > 1 else readings[-1][6]
artist = sys.argv[2] if len(sys.argv) > 2 else ""
print(f"{len(frames)} voice frames, {len(readings)} SMTC readings, title: {title}")
actions = {}
for r in readings:
    actions[r[4]] = actions.get(r[4], 0) + 1
print("clock actions:", actions)

q = urllib.parse.urlencode({"q": f"{title} {artist}".strip()})
req = urllib.request.Request("https://lrclib.net/api/search?" + q, headers={"User-Agent": "island-sync-probe"})
results = json.load(urllib.request.urlopen(req, timeout=20))
pick = None
for r in results:
    if r.get("syncedLyrics") and r.get("trackName", "").lower().startswith(title.lower()[:10]):
        pick = r
        break
if not pick:
    sys.exit("no synced lyrics found")
print(f"lyrics: {pick['trackName']} - {pick['artistName']} ({pick['duration']} s)")


def parse_lrc(text):
    out = []
    for line in text.splitlines():
        while line.startswith("["):
            close = line.find("]")
            tag = line[1:close]
            try:
                m, s = tag.split(":")
                out.append([int(m) * 60000 + round(float(s) * 1000), None])
            except ValueError:
                break
            line = line[close + 1:]
        if out and out[-1][1] is None:
            for o in out:
                if o[1] is None:
                    o[1] = line.strip()
    return sorted(out)


lines = parse_lrc(pick["syncedLyrics"])
spans = []
for i, (start, text) in enumerate(lines):
    if not text:
        continue
    nxt = lines[i + 1][0] if i + 1 < len(lines) else start + 5000
    syll = max(1, sum(1 for ch in text if ch.lower() in "aeiouy"))
    end = start + min(syll * 230, nxt - start - 80)
    if end - start >= 150:
        spans.append((start, end))


def score(lag):
    n = len(frames)
    vs = [v for _, v in frames]
    mean = sum(vs) / n
    var = sum((v - mean) ** 2 for v in vs)
    s = 0.0
    k = 0
    j = 0
    for pos, v in frames:
        x = pos + lag
        while j < len(spans) and spans[j][1] <= x:
            j += 1
        if j < len(spans) and spans[j][0] <= x:
            s += v - mean
            k += 1
        # frames are in time order within a play; reset on jumps
    p = k / n
    if p < 0.05 or p > 0.95:
        return -9
    return s / math.sqrt(var * n * p * (1 - p))


frames.sort()
best = sorted(((score(l), l) for l in range(-3000, 3001, 20)), reverse=True)
print("best shifts (correlation, ms):", [(round(c, 3), l) for c, l in best[:6]])
c, lag = best[0]
print(f"\n=> the island is {'LATE' if lag > 0 else 'EARLY'} by about {abs(lag)} ms (fit {c:.2f})")

print("score at fixed shifts:", {l: round(score(l), 3) for l in (-1500, -1200, -900, -600, -300, 0, 300, 600, 900)})
# Per line: when does the voice actually start near each line's stamp?
vs = sorted(frames)
print("\nline stamp -> first strong voice frame within -1.5..+1.5 s (clock ms)")
for start, text in lines:
    if not text or start < vs[0][0] + 1500 or start > vs[-1][0] - 1500:
        continue
    near = [(p, v) for p, v in vs if start - 1500 <= p <= start + 1500]
    onset = None
    for i in range(3, len(near)):
        if near[i][1] > 0.8 and all(near[k][1] < 0.3 for k in range(i - 3, i)):
            if onset is None or abs(near[i][0] - start) < abs(onset - start):
                onset = near[i][0]
    print(f"  {start/1000:7.2f}s  {('%+5d ms' % (onset - start)) if onset else '   -    '}  {text[:50]}")
