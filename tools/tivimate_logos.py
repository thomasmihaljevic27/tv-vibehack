#!/usr/bin/env python3
"""Build a TiviMate logos folder: readable channel logos for a dark guide, named after the channels.

TiviMate (Settings > Appearance > Logos > Logos folder) takes a channel's logo from a file in that folder
named after the channel. The logos come from github.com/tv-logo/tv-logos, which has versions drawn for
dark backgrounds; each is trimmed and centred on the same 3:2 canvas so they line up in the guide.
Logos are trademarks of their networks: the output stays local (tools/logos-out/, git-ignored).

Not usable with a provider whose channel names carry a "CA:"/"US:" prefix (tested on TiviMate 5.3.3,
Android 12): exact matching wants the provider's original name, colon included, and Android's shared
storage refuses ":" in file names; "_", a space, " -" and look-alike colons don't match either. TiviMate
also reads the folder only at start-up. Inexact matching does pick these files up, but gives every other
channel the nearest file too. A logo-only XMLTV source didn't help: TiviMate marked it as failed.

Usage:
    python tools/tivimate_logos.py                     build tools/logos-out/
    TV_HOST=<tv ip> python tools/tivimate_logos.py --push    also copy them to /sdcard/TiviMateLogos
Needs Pillow (pip install pillow).
"""
import colorsys
import os
import subprocess
import sys
import urllib.request

from PIL import Image

BASE = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "logos-out")
REMOTE = "/sdcard/TiviMateLogos"
# TiviMate's guide background, for the contrast check.
GUIDE_BG = (31, 37, 48)
CANVAS = (360, 240)
PAD = 16

# Channel name as TiviMate shows it -> tv-logos file, and whether to lift dark colours that vanish on the guide.
LOGOS = {
    "BNN HD": ("canada/bnn-bloomberg-ca", True),
    "CBC News Network": ("canada/cbc-news-network-ca", False),
    "CTV News": ("canada/ctv-news-ca", False),
    "CP24 HD": ("canada/cp24-ca", False),
    "City TV Toronto": ("canada/city-tv-ca", False),
    "Global Toronto": ("canada/global-toronto-ca", False),
    "Slice": ("canada/slice-ca", False),
    "The Weather Network": ("canada/the-weather-network-ca", False),
    # The SN badges stay legible at guide size; the long SPORTSNET wordmarks don't.
    "Sportsnet 360": ("canada/sportsnet-sn360-ca", False),
    "Sportsnet East": ("canada/sportsnet-sne-ca", False),
    "Sportsnet One": ("canada/sportsnet-sn1-ca", False),
    "Sportsnet Ontario": ("canada/sportsnet-sno-ca", False),
    "Sportsnet Pacific": ("canada/sportsnet-snp-ca", False),
    "Sportsnet West": ("canada/sportsnet-snw-ca", False),
    "US: CBS News": ("united-states/cbs-news-us", False),
    "US: ABC News": ("united-states/abc-news-light-us", False),
    "US: Bloomberg TV": ("united-states/bloomberg-television-us", False),
    "US: ABC": ("united-states/abc-white-us", False),
    "US: MS NOW": ("united-states/ms-now-us", True),
    "US: Bravo": ("united-states/bravo-us", False),
    "US: Comedy Central": ("united-states/comedy-central-us", False),
    "US: NBC": ("united-states/nbc-us", False),
    "US: CNBC": ("united-states/cnbc-us", False),
    "US: TNT": ("united-states/tnt-us", False),
    "E! Entertainment": ("united-states/e-entertainment-us", False),
    "UK: BBC News": ("united-kingdom/bbc-news-uk", False),
}


def luminance(rgb):
    def channel(c):
        c /= 255
        return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = (channel(c) for c in rgb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a, b):
    la, lb = sorted((luminance(a), luminance(b)), reverse=True)
    return (la + 0.05) / (lb + 0.05)


def lift(im, target=3.0):
    """Raises the lightness of colours below `target` contrast against the guide, keeping their hue."""
    px = im.load()
    for y in range(im.height):
        for x in range(im.width):
            r, g, b, a = px[x, y]
            if a == 0 or contrast((r, g, b), GUIDE_BG) >= target:
                continue
            h, l, s = colorsys.rgb_to_hls(r / 255, g / 255, b / 255)
            while l < 0.95 and contrast(tuple(int(c * 255) for c in colorsys.hls_to_rgb(h, l, s)), GUIDE_BG) < target:
                l += 0.02
            px[x, y] = tuple(int(c * 255) for c in colorsys.hls_to_rgb(h, l, s)) + (a,)
    return im


def build(name, path, lift_dark):
    raw = os.path.join(OUT, ".src", path.split("/")[-1] + ".png")
    if not os.path.exists(raw):
        os.makedirs(os.path.dirname(raw), exist_ok=True)
        req = urllib.request.Request(BASE + path + ".png", headers={"User-Agent": "tv-vibehack"})
        with urllib.request.urlopen(req, timeout=30) as r, open(raw, "wb") as f:
            f.write(r.read())
    im = Image.open(raw).convert("RGBA")
    im = im.crop(im.getbbox())
    if lift_dark:
        im = lift(im)
    im.thumbnail((CANVAS[0] - 2 * PAD, CANVAS[1] - 2 * PAD), Image.LANCZOS)
    canvas = Image.new("RGBA", CANVAS, (0, 0, 0, 0))
    canvas.paste(im, ((CANVAS[0] - im.width) // 2, (CANVAS[1] - im.height) // 2), im)
    # Windows can't name a file "US: CBS News.png"; the TV copy gets the real name in main().
    out = os.path.join(OUT, name.replace(":", " -") + ".png")
    canvas.save(out)
    return out, name + ".png"


def main():
    os.makedirs(OUT, exist_ok=True)
    built = [build(name, path, lift_dark) for name, (path, lift_dark) in LOGOS.items()]
    print(f"built {len(built)} logos in {OUT}")
    if "--push" in sys.argv:
        # tv.py needs adb_shell from the tools venv, which may not have Pillow.
        here = os.path.dirname(os.path.abspath(__file__))
        py = next((p for p in (os.path.join(here, "venv", "Scripts", "python.exe"), os.path.join(here, "venv", "bin", "python"))
                   if os.path.exists(p)), sys.executable)
        tv = [py, "-I", os.path.join(here, "tv.py")]
        subprocess.run(tv + [f"mkdir -p '{REMOTE}'"], check=True)
        for local, remote in built:
            subprocess.run(tv + ["--push", local, REMOTE + "/" + remote], check=True)
        print(f"pushed to {REMOTE}")


if __name__ == "__main__":
    main()
