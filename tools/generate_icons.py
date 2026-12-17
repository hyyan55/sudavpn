#!/usr/bin/env python3
"""Generate SudaVPN launcher icons in CI (text-only snapshot push).

Redraws the exact chosen identity: globe in Sudan flag colors
(red/white/black stripes + green hoist triangle) with a green orbit ring,
on the dark #080E0A background. Same geometry as the approved identity pack.
Outputs legacy/round icons at 48/72/96/144/192 and adaptive foregrounds at
108/162/216/324/432 with the artwork at 50% of the layer, inside the
central safe zone so no launcher mask clips it.
"""
from PIL import Image, ImageDraw
import os

SS = 2
S = 1024 * SS
RED = (210, 16, 52, 255)
WHITE = (255, 255, 255, 255)
BLACK = (10, 10, 10, 255)
GREEN = (0, 114, 41, 255)
BG = (8, 14, 10, 255)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")


def flag_fill(box):
    img = Image.new("RGBA", (S, S), BLACK)
    d = ImageDraw.Draw(img)
    x0, y0, x1, y1 = [v * SS for v in box]
    third = (y1 - y0) / 3
    d.rectangle([0, y0, S, y0 + third], fill=RED)
    d.rectangle([0, y0 + third, S, y0 + 2 * third], fill=WHITE)
    d.rectangle([0, y0 + 2 * third, S, y1], fill=BLACK)
    d.polygon([(x0, y0), (x0, y1), (x0 + (x1 - x0) * 0.42, (y0 + y1) / 2)], fill=GREEN)
    return img


def globe_symbol():
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).ellipse([172 * SS, 172 * SS, 852 * SS, 852 * SS], fill=255)
    img.paste(flag_fill((172, 172, 852, 852)), (0, 0), mask)
    overlay = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    for rx in (120, 235, 340):
        od.ellipse([(512 - rx) * SS, 172 * SS, (512 + rx) * SS, 852 * SS],
                   outline=(10, 10, 10, 160), width=13 * SS)
    for y in (340, 512, 684):
        od.line([(172 * SS, y * SS), (852 * SS, y * SS)],
                fill=(10, 10, 10, 140), width=11 * SS)
    img.paste(overlay, (0, 0),
              Image.composite(overlay.split()[3], Image.new("L", (S, S), 0), mask))
    d = ImageDraw.Draw(img)
    d.ellipse([172 * SS, 172 * SS, 852 * SS, 852 * SS], outline=WHITE, width=26 * SS)
    ring = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(ring).ellipse([92 * SS, 392 * SS, 932 * SS, 632 * SS],
                                 outline=GREEN, width=34 * SS)
    ring = ring.rotate(24, resample=Image.BICUBIC, center=(S / 2, S / 2))
    img.alpha_composite(ring)
    d = ImageDraw.Draw(img)
    d.ellipse([792 * SS, 238 * SS, 892 * SS, 338 * SS],
              fill=RED, outline=WHITE, width=16 * SS)
    return img  # 2048x2048 supersampled


def master_icon(symbol_ss):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(img).rounded_rectangle([0, 0, S - 1, S - 1], radius=225 * SS, fill=BG)
    img.alpha_composite(symbol_ss)
    return img.resize((1024, 1024), Image.LANCZOS)


def main():
    symbol_ss = globe_symbol()
    symbol = symbol_ss.resize((1024, 1024), Image.LANCZOS)
    master = master_icon(symbol_ss)
    cropped = symbol.crop(symbol.split()[3].getbbox())

    densities = [("mdpi", 48, 108), ("hdpi", 72, 162), ("xhdpi", 96, 216),
                 ("xxhdpi", 144, 324), ("xxxhdpi", 192, 432)]
    for name, legacy_px, fg_px in densities:
        out_dir = os.path.join(RES, "mipmap-" + name)
        os.makedirs(out_dir, exist_ok=True)
        icon = master.resize((legacy_px, legacy_px), Image.LANCZOS)
        icon.save(os.path.join(out_dir, "ic_launcher.png"))
        icon.save(os.path.join(out_dir, "ic_launcher_round.png"))

        fg = Image.new("RGBA", (fg_px, fg_px), (0, 0, 0, 0))
        art = int(fg_px * 0.5)
        sym = cropped.copy()
        sym.thumbnail((art, art), Image.LANCZOS)
        fg.alpha_composite(sym, ((fg_px - sym.width) // 2, (fg_px - sym.height) // 2))
        fg.save(os.path.join(out_dir, "ic_launcher_foreground.png"))
        print(name, legacy_px, fg_px)


if __name__ == "__main__":
    main()
