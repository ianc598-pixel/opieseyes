#!/usr/bin/env python3
"""Generate Android launcher icons and splash screens for OpiesEyes.

Reads the PWA icon (android-app/www/icon-512.png, downloaded from the live
site in CI) and writes the density-specific launcher icons and splash
screens under android/app/src/main/res/.

These PNGs are binary and are NOT stored in the git repo, so they are
regenerated on every CI build. Run from anywhere:
    python3 android-app/tools/generate-icons.py
"""
from pathlib import Path

from PIL import Image, ImageDraw

APP = Path(__file__).resolve().parent.parent  # android-app/
SRC_ICON = APP / "www" / "icon-512.png"
RES = APP / "android" / "app" / "src" / "main" / "res"

# density -> scale factor (mdpi is the 1x baseline)
DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}


def load_icon() -> Image.Image:
    return Image.open(SRC_ICON).convert("RGBA")


def launcher_icons(icon: Image.Image) -> None:
    """ic_launcher.png, ic_launcher_round.png and the adaptive-icon
    foreground for every density."""
    for name, scale in DENSITIES.items():
        size = int(48 * scale)  # ic_launcher / ic_launcher_round
        fg_canvas = int(108 * scale)  # adaptive foreground canvas (108dp)
        fg_art = int(round(fg_canvas * 66 / 108))  # artwork in 66dp safe zone

        # Square launcher icon.
        sq = icon.resize((size, size), Image.LANCZOS)
        out_dir = RES / f"mipmap-{name}"
        out_dir.mkdir(parents=True, exist_ok=True)
        sq.save(out_dir / "ic_launcher.png")

        # Round launcher icon (circular crop of the square icon).
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size, size), fill=255)
        rnd = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        rnd.paste(sq, (0, 0), mask)
        rnd.save(out_dir / "ic_launcher_round.png")

        # Adaptive-icon foreground: artwork centred in a transparent canvas.
        fg = Image.new("RGBA", (fg_canvas, fg_canvas), (0, 0, 0, 0))
        art = icon.resize((fg_art, fg_art), Image.LANCZOS)
        fg.paste(art, ((fg_canvas - fg_art) // 2, (fg_canvas - fg_art) // 2), art)
        fg.save(out_dir / "ic_launcher_foreground.png")


def splash_screens(icon: Image.Image) -> None:
    """White splash screens with the icon centred (Capacitor default style).

    (folder, width, height); the icon is 48dp, scaled by density.
    """
    screens = [
        ("drawable", 480, 320, 1.0),
        ("drawable-land-mdpi", 480, 320, 1.0),
        ("drawable-land-hdpi", 800, 480, 1.5),
        ("drawable-land-xhdpi", 1280, 720, 2.0),
        ("drawable-land-xxhdpi", 1600, 960, 3.0),
        ("drawable-land-xxxhdpi", 1920, 1280, 4.0),
        ("drawable-port-mdpi", 320, 480, 1.0),
        ("drawable-port-hdpi", 480, 800, 1.5),
        ("drawable-port-xhdpi", 720, 1280, 2.0),
        ("drawable-port-xxhdpi", 960, 1600, 3.0),
        ("drawable-port-xxxhdpi", 1280, 1920, 4.0),
    ]
    for folder, w, h, mult in screens:
        side = int(48 * mult)
        canvas = Image.new("RGB", (w, h), (255, 255, 255))
        art = icon.resize((side, side), Image.LANCZOS)
        canvas.paste(art, ((w - side) // 2, (h - side) // 2), art)
        out_dir = RES / folder
        out_dir.mkdir(parents=True, exist_ok=True)
        canvas.save(out_dir / "splash.png")


def main() -> None:
    icon = load_icon()
    launcher_icons(icon)
    splash_screens(icon)
    print(f"Generated launcher icons and splash screens from {SRC_ICON}")


if __name__ == "__main__":
    main()
