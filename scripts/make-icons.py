#!/usr/bin/env python3
"""Makes every variant of the app's icon from one picture: a motif on a plain, dark ground.

    scripts/make-icons.py [picture] [res directory] [preview picture]

The defaults are docs/icon/slicy-icon.png and app/src/main/res. Needs Pillow and numpy. The
build does not run this script: what it writes is checked in.

For mdpi, hdpi, xhdpi, xxhdpi and xxxhdpi it writes

    mipmap-*/ic_launcher_foreground.png   the motif, cut free from the ground of the picture
    mipmap-*/ic_launcher_monochrome.png   the motif in one colour: the themed icons of Android 13
    drawable-*/ic_notification.png        the outline of the motif: the status bar
    drawable-*/app_icon_picture.png       the picture itself, as the page «Über die App» shows it

and it prints the colour of the picture's ground, which is the icon's background
(icon_background in values/colors.xml). mipmap-anydpi/ic_launcher.xml puts the layers together.
The app runs on Android 9 and newer, where every launcher takes this adaptive icon, for round
icons as well: there are no icons of the older kind, which no device would ever show.

The picture fills the 72 dp that a launcher shows of the 108 dp of an adaptive icon. So the icon
is the picture itself, cut to whatever shape the launcher gives its icons, and the motif has to
stay inside the circle of 66 dp that no shape cuts: the script fails if it does not. The
foreground laid over the background colour gives the scaled picture again; the script measures
how exactly and fails if a difference could be seen.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
LAYER_DP = 108          # a layer of an adaptive icon
SEEN_DP = 72            # what a launcher shows of it
SAFE_DP = 66            # the circle that no shape of a launcher cuts
STATUS_DP = 24          # an icon of the status bar ...
STATUS_MOTIF_DP = 20    # ... and the room for its motif, as Android asks for
ABOUT_DP = 64           # the icon at the top of the page «Über die App»
# How far a pixel is from the colour of the ground, in steps of 255: below NEAR it is ground
# (the ground of a picture is never perfectly even), from SOLID on it is the motif itself.
NEAR, SOLID = 8.0, 48.0
# ... and how much darker than the ground a pixel may be before that counts as paint
SLACK = 2.0
# The most that the foreground over the background may differ from the scaled picture, in a
# single pixel: nobody sees 4 steps of 255 in the rim of a motif.
EXACT = 4.0


def smoothstep(low, high, x):
    t = np.clip((x - low) / (high - low), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def scaled(plane, size):
    """
    One plane of numbers, scaled down to size x size. The filter weighs no pixel negatively: a
    sharper one overshoots at the bright edges of the motif, and then paint and cover, which are
    scaled one by one, no longer add up to the scaled picture.
    """
    picture = Image.fromarray(np.ascontiguousarray(plane, dtype=np.float32))
    return np.asarray(picture.resize((size, size), Image.HAMMING), dtype=np.float64)


def grown(mask, radius):
    picture = Image.fromarray((mask * 255).astype(np.uint8))
    return np.asarray(picture.filter(ImageFilter.MaxFilter(2 * radius + 1))) > 127


def shrunk(mask, radius):
    picture = Image.fromarray((mask * 255).astype(np.uint8))
    return np.asarray(picture.filter(ImageFilter.MinFilter(2 * radius + 1))) > 127


def write(path, rgb, alpha):
    path.parent.mkdir(parents=True, exist_ok=True)
    pixels = np.dstack([np.broadcast_to(rgb, alpha.shape + (3,)), alpha]).round().astype(np.uint8)
    Image.fromarray(pixels, "RGBA").save(path, optimize=True)


def main():
    source = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "docs/icon/slicy-icon.png"
    res = Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "app/src/main/res"
    preview = Path(sys.argv[3]) if len(sys.argv) > 3 else None

    picture = np.asarray(Image.open(source).convert("RGB"), dtype=np.float64)
    height, width, _ = picture.shape
    if height != width or width < 4 * SEEN_DP * 2:
        sys.exit(f"{source}: the picture must be square and at least {8 * SEEN_DP} pixels wide")

    # the ground: what the rim of the picture shows
    rim = max(2, round(width * 0.03))
    edge = np.concatenate([picture[:rim].reshape(-1, 3), picture[-rim:].reshape(-1, 3),
                           picture[rim:-rim, :rim].reshape(-1, 3), picture[rim:-rim, -rim:].reshape(-1, 3)])
    ground = np.median(edge, axis=0)
    uneven = np.abs(edge - ground).max()
    if uneven >= NEAR:
        sys.exit(f"{source}: the rim of the picture is not one colour (off by up to {uneven:.0f} of 255)")

    away = np.abs(picture - ground).max(axis=2)
    # where the motif is: without single stray pixels, and with a little room for its glow
    room = max(2, round(width * 0.008))
    motif = grown(grown(shrunk(away > NEAR, 1), 1), room)

    # The least cover that explains a pixel as a colour over the ground, rising to full cover
    # where the pixel is far from the ground. With any cover in between,
    #     paint + (1 - cover) * ground = picture
    # holds exactly; a solid motif also looks right over another background than its own.
    lighter = np.clip((picture - ground) / (255.0 - ground), 0.0, 1.0).max(axis=2)
    # A motif may have a fine dark rim: darker than the ground is paint, too. Without the slack a
    # ground that is nearly black in one channel would turn one step of noise into a lot of cover.
    darker = np.where(ground >= 4.0 * SLACK, (ground - picture - SLACK) / np.maximum(ground - SLACK, 1.0), 0.0)
    least = np.maximum(lighter, np.clip(darker, 0.0, 1.0).max(axis=2))
    solid = smoothstep(NEAR, SOLID, away)
    cover = (least + (1.0 - least) * solid) * motif
    paint = np.clip(picture - (1.0 - cover)[..., None] * ground, 0.0, 255.0) * motif[..., None]
    shape = solid * motif
    # how light a place of the motif is, whatever its colour: for the icon in one colour
    light = picture.max(axis=2) / 255.0
    light = np.clip(light / np.percentile(light[shape > 0.5], 99.0), 0.0, 1.0)
    single = shape * (0.30 + 0.70 * light ** 1.5)

    # the motif has to stay inside the circle that no launcher cuts
    rows, columns = np.nonzero(shape > 0.5)
    centre = (width - 1) / 2.0
    reach = np.hypot(rows - centre, columns - centre).max() / width * SEEN_DP
    print(f"ground #{int(ground[0]):02X}{int(ground[1]):02X}{int(ground[2]):02X}, "
          f"motif reaches {reach:.1f} dp from the centre (safe: {SAFE_DP / 2} dp)")
    if reach > SAFE_DP / 2:
        sys.exit("the motif is too large: a launcher with round icons would cut it")

    top, bottom, left, right = rows.min(), rows.max() + 1, columns.min(), columns.max() + 1
    side = max(bottom - top, right - left)
    outline = np.zeros((side, side))
    y, x = (side - (bottom - top)) // 2, (side - (right - left)) // 2
    outline[y:y + bottom - top, x:x + right - left] = shape[top:bottom, left:right]

    sheets = []
    for name, factor in DENSITIES.items():
        layer, seen = round(LAYER_DP * factor), round(SEEN_DP * factor)
        margin = (layer - seen) // 2

        a = np.clip(scaled(cover, seen), 0.0, 1.0)
        a8 = np.round(a * 255.0)
        p = np.clip(np.dstack([scaled(paint[..., c], seen) for c in range(3)]), 0.0, 255.0)
        rgb = np.where(a8[..., None] > 0, p / np.maximum(a[..., None], 1e-6), 0.0).clip(0.0, 255.0)
        foreground_rgb = np.zeros((layer, layer, 3))
        foreground_a = np.zeros((layer, layer))
        foreground_rgb[margin:margin + seen, margin:margin + seen] = rgb
        foreground_a[margin:margin + seen, margin:margin + seen] = a8
        write(res / f"mipmap-{name}/ic_launcher_foreground.png", foreground_rgb, foreground_a)

        # the proof: over its background the foreground is the scaled picture
        wanted = np.clip(np.dstack([scaled(picture[..., c], seen) for c in range(3)]), 0.0, 255.0)
        got = rgb.round() * (a8 / 255.0)[..., None] + (1.0 - a8 / 255.0)[..., None] * ground
        off = np.abs(got - wanted).max(axis=2)
        inside = off[a8 > 0].max()
        print(f"{name:8s} foreground {layer} px: off by {inside:.1f} of 255 in the motif, "
              f"{off.max():.1f} in the ground")
        if inside > EXACT or off.max() > NEAR:
            sys.exit("the foreground over the background is not the picture")

        mono = np.zeros((layer, layer))
        mono[margin:margin + seen, margin:margin + seen] = np.clip(scaled(single, seen), 0.0, 1.0) * 255.0
        write(res / f"mipmap-{name}/ic_launcher_monochrome.png", np.zeros(3), mono)

        status, inner = round(STATUS_DP * factor), round(STATUS_MOTIF_DP * factor)
        small = np.zeros((status, status))
        edge_px = (status - inner) // 2
        small[edge_px:edge_px + inner, edge_px:edge_px + inner] = np.clip(scaled(outline, inner), 0.0, 1.0) * 255.0
        write(res / f"drawable-{name}/ic_notification.png", np.full(3, 255.0), small)

        # the page «Über die App» shows the icon as a launcher does: the whole picture, cut round
        about = round(ABOUT_DP * factor)
        whole = np.clip(np.dstack([scaled(picture[..., c], about) for c in range(3)]), 0.0, 255.0)
        write(res / f"drawable-{name}/app_icon_picture.png", whole, np.full((about, about), 255.0))

        sheets.append((name, layer, foreground_rgb, foreground_a, mono, small))

    if preview is not None:
        draw_preview(preview, sheets, ground)


def draw_preview(path, sheets, ground):
    """The icon as launchers cut it, in one colour and in the status bar: to look at, not shipped."""
    name, layer, rgb, alpha, mono, small = sheets[-1]
    seen = round(layer * SEEN_DP / LAYER_DP)
    margin = (layer - seen) // 2
    a = (alpha / 255.0)[..., None]
    full = (rgb.round() * a + (1.0 - a) * ground)[margin:margin + seen, margin:margin + seen]
    yy, xx = np.mgrid[0:seen, 0:seen]
    u, v = (xx - (seen - 1) / 2.0) / (seen / 2.0), (yy - (seen - 1) / 2.0) / (seen / 2.0)

    def cut(power, radius=1.0):
        return np.clip((radius - (np.abs(u) ** power + np.abs(v) ** power) ** (1.0 / power)) * seen / 2.0 + 0.5, 0.0, 1.0)

    shapes = {"circle": cut(2.0), "squircle": cut(4.0), "rounded square": cut(8.0), "square": np.ones((seen, seen))}
    wall = np.array([58.0, 60.0, 66.0])
    tiles = []
    for mask in shapes.values():
        tiles.append(full * mask[..., None] + wall * (1.0 - mask[..., None]))
    # themed: light on dark and dark on light, as Android 13 tints the monochrome layer
    m = (mono / 255.0)[margin:margin + seen, margin:margin + seen][..., None]
    for back, tint in ((np.array([28.0, 43.0, 61.0]), np.array([190.0, 215.0, 255.0])),
                       (np.array([212.0, 228.0, 255.0]), np.array([12.0, 42.0, 82.0]))):
        tile = tint * m + back * (1.0 - m)
        mask = shapes["circle"][..., None]
        tiles.append(tile * mask + wall * (1.0 - mask))
    # the status bar, four times enlarged
    s = (small / 255.0)[..., None]
    bar = np.array([255.0, 255.0, 255.0]) * s + np.array([20.0, 20.0, 24.0]) * (1.0 - s)
    bar = np.asarray(Image.fromarray(bar.round().astype(np.uint8)).resize((seen, seen), Image.NEAREST), dtype=np.float64)
    tiles.append(bar)
    # the icon as small as a launcher shows it on a usual phone (48 dp at xxhdpi), not enlarged
    tiny_size = 144
    tiny = np.asarray(Image.fromarray(tiles[0].round().astype(np.uint8)).resize((tiny_size, tiny_size), Image.LANCZOS), dtype=np.float64)
    pad = np.empty((seen, seen, 3))
    pad[:] = wall
    o = (seen - tiny_size) // 2
    pad[o:o + tiny_size, o:o + tiny_size] = tiny
    tiles.append(pad)

    gap = 24
    sheet = np.empty((seen + 2 * gap, len(tiles) * (seen + gap) + gap, 3))
    sheet[:] = wall
    for i, tile in enumerate(tiles):
        x = gap + i * (seen + gap)
        sheet[gap:gap + seen, x:x + seen] = tile
    path.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(sheet.round().astype(np.uint8)).save(path)
    print(f"preview: {path}")


if __name__ == "__main__":
    main()
