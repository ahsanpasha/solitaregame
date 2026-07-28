#!/usr/bin/env python3
"""
Generate Solitaire Cash–style card templates + submit button for APK assets.

Matched to Cash portrait cards (see device screenshots):
  - cream/off-white face, thin dark edge, rounded corners
  - subtle diagonal gloss across the face
  - top-left: bold rank with suit glyph to its right (primary match cue)
  - large solid jumbo center rank (with light gloss split) — no center suit
  - no mirrored bottom-right index
  - purple back, white inner border, diamond mesh + script "Solitaire" mark

Higher native resolution (210×300) improves OpenCV template matching after
downscale to TemplateBank size (84×120).
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
CARD_DIR = ROOT / "app" / "src" / "main" / "assets" / "card_templates"
UI_DIR = ROOT / "app" / "src" / "main" / "assets" / "ui_templates"

W, H = 210, 300  # native crop size (resized by TemplateBank)

RANKS = ["A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K"]
SUITS = {
    "H": ("♥", (229, 28, 61)),
    "D": ("♦", (229, 28, 61)),
    "C": ("♣", (28, 28, 30)),
    "S": ("♠", (28, 28, 30)),
}

FACE = (249, 247, 242)
FACE_SHADE = (236, 232, 224)
BORDER = (55, 55, 58)
PURPLE = (99, 40, 186)
PURPLE_DEEP = (72, 24, 150)
PURPLE_MID = (120, 55, 205)


def load_font(size: int, bold: bool = True) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        # macOS — heavy faces first for Cash-like jumbo indices
        "/System/Library/Fonts/Supplemental/Arial Black.ttf" if bold else "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/System/Library/Fonts/Supplemental/Arial Bold.ttf" if bold else "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/Library/Fonts/Arial Unicode.ttf",
        "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
        "/System/Library/Fonts/Helvetica.ttc",
        # Windows
        "C:/Windows/Fonts/ariblk.ttf" if bold else "C:/Windows/Fonts/arial.ttf",
        "C:/Windows/Fonts/arialbd.ttf" if bold else "C:/Windows/Fonts/arial.ttf",
        "C:/Windows/Fonts/segoeuib.ttf" if bold else "C:/Windows/Fonts/segoeui.ttf",
        "C:/Windows/Fonts/arial.ttf",
        # Linux
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    ]
    for path in candidates:
        try:
            return ImageFont.truetype(path, size)
        except OSError:
            continue
    return ImageFont.load_default()


def load_script_font(size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        "/System/Library/Fonts/Supplemental/Snell Roundhand.ttf",
        "/System/Library/Fonts/Supplemental/Brush Script.ttf",
        "/Library/Fonts/Brush Script.ttf",
        "/System/Library/Fonts/Supplemental/Zapfino.ttf",
        "C:/Windows/Fonts/segoesc.ttf",
        "C:/Windows/Fonts/ITCEDSCR.TTF",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]
    for path in candidates:
        try:
            return ImageFont.truetype(path, size)
        except OSError:
            continue
    return load_font(size, bold=False)


def rounded_rect(draw: ImageDraw.ImageDraw, box, radius: int, fill, outline=None, width: int = 1):
    draw.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def draw_face(rank: str, suit_key: str) -> Image.Image:
    symbol, color = SUITS[suit_key]
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    r = 22

    # Cream face with soft bottom-right shade (subtle plastic depth)
    rounded_rect(draw, (1, 1, W - 2, H - 2), r, FACE, outline=BORDER, width=2)
    shade = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shade)
    sd.polygon(
        [(int(W * 0.45), H - 2), (W - 2, int(H * 0.45)), (W - 2, H - 2)],
        fill=(*FACE_SHADE, 70),
    )
    # Soft top-left highlight
    sd.polygon(
        [(2, 2), (int(W * 0.75), 2), (2, int(H * 0.55))],
        fill=(255, 255, 255, 35),
    )
    img = Image.alpha_composite(img, shade)
    draw = ImageDraw.Draw(img)

    # Corner index: rank + suit side-by-side (Cash layout)
    corner_font = load_font(36 if rank != "10" else 28)
    suit_font = load_font(28)
    pad_x, pad_y = 12, 8
    draw.text((pad_x, pad_y), rank, font=corner_font, fill=color)

    rb = draw.textbbox((pad_x, pad_y), rank, font=corner_font)
    suit_x = rb[2] + (2 if rank != "10" else 1)
    suit_y = pad_y + (6 if rank != "10" else 8)
    draw.text((suit_x, suit_y), symbol, font=suit_font, fill=color)

    # Jumbo center rank — solid opaque (Cash hallmark)
    center_font = load_font(152 if rank != "10" else 118)
    bbox = draw.textbbox((0, 0), rank, font=center_font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    x = (W - tw) / 2 - bbox[0]
    y = H * 0.48 - th / 2 - bbox[1]
    # Slight highlight pass then solid fill for a soft sheen on the glyph
    highlight = (
        min(255, color[0] + 28),
        min(255, color[1] + 22),
        min(255, color[2] + 22),
    )
    draw.text((x - 1, y - 1), rank, font=center_font, fill=highlight)
    draw.text((x, y), rank, font=center_font, fill=color)

    return img.convert("RGB")


def draw_back() -> Image.Image:
    """Purple patterned back with white border + Solitaire diamond mark."""
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    r = 22

    # Outer charcoal frame, then white rim, then purple field
    rounded_rect(draw, (0, 0, W - 1, H - 1), r, (45, 45, 48))
    rounded_rect(draw, (4, 4, W - 5, H - 5), r - 3, (250, 250, 252))
    rounded_rect(draw, (10, 10, W - 11, H - 11), r - 6, PURPLE)

    # Diamond / rhombus mesh
    overlay = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    step = 16
    ink_a = (160, 90, 230, 70)
    ink_b = (60, 20, 120, 90)
    for y in range(18, H - 18, step):
        for x in range(18, W - 18, step):
            s = 6
            fill = ink_a if ((x // step) + (y // step)) % 2 == 0 else ink_b
            od.polygon([(x, y - s), (x + s, y), (x, y + s), (x - s, y)], fill=fill)
    img.alpha_composite(overlay)

    # Center diamond badge
    cx, cy = W // 2, H // 2
    badge = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    bd = ImageDraw.Draw(badge)
    ds = 58
    diamond = [(cx, cy - ds), (cx + ds, cy), (cx, cy + ds), (cx - ds, cy)]
    bd.polygon(diamond, fill=(*PURPLE_DEEP, 230), outline=(230, 210, 255, 220))
    # Inner diamond
    ds2 = 44
    bd.polygon(
        [(cx, cy - ds2), (cx + ds2, cy), (cx, cy + ds2), (cx - ds2, cy)],
        fill=(*PURPLE_MID, 200),
        outline=(200, 170, 255, 160),
    )
    img.alpha_composite(badge)

    # Script "Solitaire"
    script = load_script_font(22)
    td = ImageDraw.Draw(img)
    text = "Solitaire"
    tb = td.textbbox((0, 0), text, font=script)
    tw, th = tb[2] - tb[0], tb[3] - tb[1]
    tx, ty = cx - tw / 2 - tb[0], cy - th / 2 - tb[1]
    td.text((tx + 1, ty + 1), text, font=script, fill=(40, 10, 70, 180))
    td.text((tx, ty), text, font=script, fill=(235, 220, 255, 240))

    return img.convert("RGB")


def draw_submit() -> Image.Image:
    """Gold rounded SUBMIT button (typical Cash victory CTA)."""
    bw, bh = 360, 88
    button = Image.new("RGBA", (bw, bh), (0, 0, 0, 0))
    bd = ImageDraw.Draw(button)
    bd.rounded_rectangle((0, 0, bw - 6, bh - 8), radius=28, fill=(255, 200, 48), outline=(190, 140, 15), width=2)
    bd.rounded_rectangle((8, 6, bw - 14, 28), radius=12, fill=(255, 235, 140, 160))

    font = load_font(36)
    text = "SUBMIT"
    bbox = bd.textbbox((0, 0), text, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    tx = ((bw - 6) - tw) / 2
    ty = ((bh - 8) - th) / 2 - 2
    bd.text((tx + 1, ty + 1), text, font=font, fill=(120, 70, 0, 180))
    bd.text((tx, ty), text, font=font, fill=(70, 40, 0))
    return button.convert("RGB")


def main() -> None:
    CARD_DIR.mkdir(parents=True, exist_ok=True)
    UI_DIR.mkdir(parents=True, exist_ok=True)

    count = 0
    for suit in SUITS:
        for rank in RANKS:
            path = CARD_DIR / f"{rank}{suit}.png"
            draw_face(rank, suit).save(path, "PNG", optimize=True)
            count += 1

    draw_back().save(CARD_DIR / "BACK.png", "PNG", optimize=True)
    count += 1

    draw_submit().save(UI_DIR / "submit.png", "PNG", optimize=True)

    print(f"Wrote {count} card templates -> {CARD_DIR}")
    print(f"Wrote submit.png -> {UI_DIR / 'submit.png'}")
    files = sorted(p.name for p in CARD_DIR.glob("*.png"))
    print(f"PNG count in card_templates: {len(files)}")
    assert len(files) == 53, files
    assert (UI_DIR / "submit.png").is_file()


if __name__ == "__main__":
    main()
