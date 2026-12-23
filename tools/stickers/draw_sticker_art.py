#!/usr/bin/env python3
"""Procedurally draw the bundled NexaChat sticker catalog as PNG art.

Produces <out>/<packId>/<stickerId>.png for all six StickerCatalog packs,
drawn as flat kawaii mascot stickers on a transparent background with a
white die-cut outline — the chat-native look of Zalo/Telegram stickers.

Run:
    python tools/stickers/draw_sticker_art.py --out <raw-dir>

The result feeds tools/stickers/make_sticker_webps.py which crops, resizes
and encodes the final WebP assets under android/app/src/main/assets/stickers.

Pack and sticker ids mirror StickerCatalog.java; keep in sync.
"""

from __future__ import annotations

import argparse
import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

PACK_IDS = [
    "gc-meo-may",
    "gc-gau-bong",
    "gc-cun-con",
    "gc-tho-ngoc",
    "gc-vit-vang",
    "gc-capybara",
]

STICKER_IDS = [
    "hi", "love", "haha", "wow", "sad", "cry", "angry", "shy",
    "ok", "yes", "no", "think", "sleep", "party", "thanks", "bye",
]

SUPER = 4  # supersampling factor
CANVAS = 512 * SUPER  # drawn at 2048, downscaled to 512

# Palette per pack: fur, accent (inner ear / muzzle), blush, stroke, extras.
PALETTES = {
    "gc-meo-may": dict(
        fur=(255, 255, 255, 255), shade=(233, 238, 246, 255), accent=(255, 190, 205, 255),
        blush=(255, 173, 193, 255), stroke=(74, 80, 98, 255), collar=(110, 193, 228, 255),
        cloud=(246, 249, 253, 255),
    ),
    "gc-gau-bong": dict(
        fur=(200, 155, 109, 255), shade=(178, 132, 89, 255), accent=(243, 226, 199, 255),
        blush=(255, 150, 150, 255), stroke=(107, 74, 47, 255), ribbon=(229, 72, 77, 255),
        cloud=None,
    ),
    "gc-cun-con": dict(
        fur=(245, 201, 123, 255), shade=(224, 175, 95, 255), accent=(255, 227, 173, 255),
        blush=(255, 154, 126, 255), stroke=(122, 82, 37, 255), patch=(183, 122, 60, 255),
        cloud=None,
    ),
    "gc-tho-ngoc": dict(
        fur=(255, 255, 255, 255), shade=(240, 240, 245, 255), accent=(255, 199, 208, 255),
        blush=(255, 170, 187, 255), stroke=(90, 90, 105, 255), collar=None,
        cloud=None,
    ),
    "gc-vit-vang": dict(
        fur=(255, 217, 102, 255), shade=(240, 196, 77, 255), accent=(255, 235, 175, 255),
        blush=(255, 160, 120, 255), stroke=(138, 109, 30, 255), beak=(247, 158, 56, 255),
        cloud=None,
    ),
    "gc-capybara": dict(
        fur=(185, 138, 99, 255), shade=(163, 117, 80, 255), accent=(217, 180, 143, 255),
        blush=(235, 150, 130, 255), stroke=(110, 78, 51, 255), collar=None,
        cloud=None,
    ),
}

HEAD = (CANVAS // 2, int(CANVAS * 0.46))
HEAD_R = int(CANVAS * 0.30)
BODY_W = int(CANVAS * 0.30)
BODY_H = int(CANVAS * 0.16)
STROKE = int(CANVAS * 0.011)
EYE_DX = int(HEAD_R * 0.42)
EYE_Y = HEAD[1] - int(HEAD_R * 0.05)


def ellipse(draw, box, fill, outline=None, width=STROKE):
    draw.ellipse(box, fill=fill, outline=outline, width=width if outline else 0)


def poly(draw, points, fill, outline=None, width=STROKE):
    draw.polygon(points, fill=fill, outline=outline, width=width if outline else 0)


def stroke_color(pal):
    return pal["stroke"]


def draw_ears(draw, pack, pal):
    """Species ear shapes behind the head; returns none."""
    hx, hy = HEAD
    r = HEAD_R
    if pack == "gc-meo-may":
        for side in (-1, 1):
            base_x = hx + side * int(r * 0.62)
            tip = (hx + side * int(r * 0.92), hy - int(r * 1.28))
            poly(draw, [
                (base_x - int(r * 0.30), hy - int(r * 0.62)),
                tip,
                (base_x + int(r * 0.30), hy - int(r * 0.55)),
            ], pal["fur"], stroke_color(pal))
            ellipse(draw, [
                tip[0] - int(r * 0.13), tip[1] + int(r * 0.10),
                tip[0] + int(r * 0.13), tip[1] + int(r * 0.34),
            ], pal["accent"])
    elif pack == "gc-gau-bong":
        for side in (-1, 1):
            cx, cy = hx + side * int(r * 0.86), hy - int(r * 0.72)
            ellipse(draw, [cx - int(r * 0.34), cy - int(r * 0.34),
                            cx + int(r * 0.34), cy + int(r * 0.34)],
                    pal["fur"], stroke_color(pal))
            ellipse(draw, [cx - int(r * 0.16), cy - int(r * 0.16),
                            cx + int(r * 0.16), cy + int(r * 0.16)], pal["accent"])
    elif pack == "gc-cun-con":
        for side in (-1, 1):
            top = hy - int(r * 0.42)
            ellipse(draw, [hx + side * int(r * 0.78) - int(r * 0.42), top,
                          hx + side * int(r * 0.78) + int(r * 0.42), hy + int(r * 0.72)],
                    pal["fur"], stroke_color(pal))
    elif pack == "gc-tho-ngoc":
        for side in (-1, 1):
            bx = hx + side * int(r * 0.5)
            poly(draw, [
                (bx - int(r * 0.26), hy - int(r * 0.5)),
                (hx + side * int(r * 0.78), hy - int(r * 1.78)),
                (bx + int(r * 0.30), hy - int(r * 0.42)),
            ], pal["fur"], stroke_color(pal))
            poly(draw, [
                (bx - int(r * 0.10), hy - int(r * 0.55)),
                (hx + side * int(r * 0.62), hy - int(r * 1.5)),
                (bx + int(r * 0.16), hy - int(r * 0.5)),
            ], pal["accent"])
    elif pack == "gc-capybara":
        for side in (-1, 1):
            cx, cy = hx + side * int(r * 0.7), hy - int(r * 0.86)
            ellipse(draw, [cx - int(r * 0.18), cy - int(r * 0.13),
                          cx + int(r * 0.18), cy + int(r * 0.13)],
                    pal["fur"], stroke_color(pal))


def draw_body(draw, pack, pal):
    hx, hy = HEAD
    r = HEAD_R
    top = hy + int(r * 0.62)
    bottom = top + BODY_H
    ellipse(draw, [hx - BODY_W, top, hx + BODY_W, bottom], pal["fur"], stroke_color(pal))
    if pack == "gc-vit-vang":
        # small wing nubs
        for side in (-1, 1):
            ellipse(draw, [hx + side * int(BODY_W * 0.92) - int(r * 0.14),
                           top + int(BODY_H * 0.1),
                           hx + side * int(BODY_W * 0.92) + int(r * 0.14),
                           top + int(BODY_H * 0.78)],
                    pal["shade"], stroke_color(pal))
    if pal.get("collar"):
        draw.rectangle([hx - int(BODY_W * 0.4), top - STROKE * 2,
                        hx + int(BODY_W * 0.4), top + STROKE * 3],
                       fill=pal["collar"])
    if pack == "gc-cun-con" and pal.get("patch"):
        ellipse(draw, [hx - BODY_W, top, hx + BODY_W, bottom],
                None, None)  # keep silhouette for outline tools


def draw_face_extra(draw, pack, pal):
    """Species muzzle / nose drawn under the eyes."""
    hx, hy = HEAD
    r = HEAD_R
    if pack == "gc-gau-bong":
        ellipse(draw, [hx - int(r * 0.5), hy + int(r * 0.12),
                       hx + int(r * 0.5), hy + int(r * 0.72)], pal["accent"], stroke_color(pal))
        ellipse(draw, [hx - int(r * 0.09), hy + int(r * 0.30),
                       hx + int(r * 0.09), hy + int(r * 0.46)], stroke_color(pal))
        draw.line([(hx - int(r * 0.22), hy + int(r * 0.58)),
                   (hx, hy + int(r * 0.66)),
                   (hx + int(r * 0.22), hy + int(r * 0.58))],
                  fill=stroke_color(pal), width=STROKE)
    elif pack == "gc-vit-vang":
        ellipse(draw, [hx - int(r * 0.34), hy + int(r * 0.18),
                       hx + int(r * 0.34), hy + int(r * 0.58)], pal["beak"], stroke_color(pal))
        draw.line([(hx - int(r * 0.18), hy + int(r * 0.30)),
                   (hx + int(r * 0.18), hy + int(r * 0.30))],
                  fill=stroke_color(pal), width=STROKE)
    elif pack == "gc-capybara":
        ellipse(draw, [hx - int(r * 0.46), hy + int(r * 0.30),
                       hx + int(r * 0.46), hy + int(r * 0.86)], pal["accent"])
        ellipse(draw, [hx - int(r * 0.08), hy + int(r * 0.34),
                       hx + int(r * 0.08), hy + int(r * 0.46)], stroke_color(pal))
    elif pack == "gc-tho-ngoc":
        ellipse(draw, [hx - int(r * 0.07), hy + int(r * 0.42),
                       hx + int(r * 0.07), hy + int(r * 0.62)], (255, 255, 255, 255),
                stroke_color(pal))
    elif pack == "gc-meo-may":
        poly(draw, [(hx - int(r * 0.10), hy + int(r * 0.34)),
                    (hx + int(r * 0.10), hy + int(r * 0.34)),
                    (hx, hy + int(r * 0.52))], pal["blush"], stroke_color(pal))
        draw.line([(hx - int(r * 0.14), hy + int(r * 0.55)), (hx, hy + int(r * 0.62)),
                   (hx + int(r * 0.14), hy + int(r * 0.55))],
                  fill=stroke_color(pal), width=STROKE)


def eyes_style(emotion):
    return {
        "hi": "open", "love": "heart", "haha": "laugh", "wow": "wide",
        "sad": "droopy", "cry": "cryfount", "angry": "angry", "shy": "closed",
        "ok": "happy", "yes": "happy", "no": "annoyed", "think": "side",
        "sleep": "sleepy", "party": "happy", "thanks": "happy", "bye": "wink",
    }[emotion]


def draw_eyes(draw, style, pal):
    hx, hy = HEAD
    r = HEAD_R
    dx = EYE_DX
    y = EYE_Y
    stroke = stroke_color(pal)
    for side in (-1, 1):
        cx = hx + side * dx
        if style == "open":
            ellipse(draw, [cx - int(r * 0.11), y - int(r * 0.13),
                            cx + int(r * 0.11), y + int(r * 0.13)], stroke)
            ellipse(draw, [cx + side * int(r * 0.02) - int(r * 0.035),
                           y - int(r * 0.10), cx + side * int(r * 0.02) + int(r * 0.035),
                           y - int(r * 0.02)], (255, 255, 255, 255))
        elif style == "wide":
            ellipse(draw, [cx - int(r * 0.19), y - int(r * 0.23),
                            cx + int(r * 0.19), y + int(r * 0.23)], (255, 255, 255, 255), stroke)
            ellipse(draw, [cx - int(r * 0.085), y - int(r * 0.10),
                            cx + int(r * 0.085), y + int(r * 0.12)], stroke)
        elif style in ("happy", "laugh"):
            # upward arc, closed happy eyes
            box = [cx - int(r * 0.16), y - int(r * 0.14), cx + int(r * 0.16), y + int(r * 0.18)]
            draw.arc(box, start=200, end=340, fill=stroke, width=STROKE * 2)
        elif style == "closed":
            draw.arc([cx - int(r * 0.15), y - int(r * 0.10),
                      cx + int(r * 0.15), y + int(r * 0.12)], start=20, end=160,
                     fill=stroke, width=STROKE * 2)
        elif style == "sleepy":
            draw.line([(cx - int(r * 0.14), y), (cx + int(r * 0.14), y)],
                      fill=stroke, width=STROKE * 2)
        elif style == "wink":
            if side < 0:
                ellipse(draw, [cx - int(r * 0.11), y - int(r * 0.13),
                              cx + int(r * 0.11), y + int(r * 0.13)], stroke)
            else:
                draw.arc([cx - int(r * 0.15), y - int(r * 0.10),
                          cx + int(r * 0.15), y + int(r * 0.12)], start=20, end=160,
                         fill=stroke, width=STROKE * 2)
        elif style == "droopy":
            ellipse(draw, [cx - int(r * 0.10), y - int(r * 0.09),
                           cx + int(r * 0.10), y + int(r * 0.09)], stroke)
            draw.line([(cx - int(r * 0.16), y - int(r * 0.24)),
                       (cx + int(r * 0.16), y - int(r * 0.20))],
                      fill=stroke, width=STROKE)
        elif style == "cryfount":
            ellipse(draw, [cx - int(r * 0.10), y - int(r * 0.11),
                           cx + int(r * 0.10), y + int(r * 0.11)], stroke)
        elif style == "angry":
            ellipse(draw, [cx - int(r * 0.10), y - int(r * 0.10),
                           cx + int(r * 0.10), y + int(r * 0.12)], stroke)
            draw.line([(cx - side * int(r * 0.18), y - int(r * 0.26)),
                       (cx + side * int(r * 0.06), y - int(r * 0.14))],
                      fill=stroke, width=STROKE)
        elif style == "annoyed":
            draw.line([(cx - int(r * 0.13), y - int(r * 0.05)),
                       (cx + int(r * 0.13), y - int(r * 0.05))],
                      fill=stroke, width=STROKE * 2)
        elif style == "side":
            ellipse(draw, [cx - int(r * 0.10), y - int(r * 0.07),
                           cx + int(r * 0.10), y + int(r * 0.09)], stroke)
            draw.line([(cx - side * int(r * 0.20), y - int(r * 0.22)),
                       (cx + side * int(r * 0.10), y - int(r * 0.12))],
                      fill=stroke, width=STROKE)
        elif style == "heart":
            heart(draw, cx, y, int(r * 0.24), (236, 84, 96, 255), stroke)


def heart(draw, cx, cy, size, fill, outline):
    # two circles + triangle
    ellipse(draw, [cx - size, cy - size, cx, cy], fill, outline)
    ellipse(draw, [cx, cy - size, cx + size, cy], fill, outline)
    poly(draw, [(cx - int(size * 0.96), cy - int(size * 0.1)),
                (cx + int(size * 0.96), cy - int(size * 0.1)),
                (cx, cy + int(size * 1.15))], fill, outline)


def draw_blush(draw, pal, strong=False):
    hx, hy = HEAD
    r = HEAD_R
    alpha = pal["blush"]
    if strong:
        alpha = (alpha[0], alpha[1], alpha[2], 255)
    for side in (-1, 1):
        cx = hx + side * int(r * 0.78)
        cy = hy + int(r * 0.30)
        ellipse(draw, [cx - int(r * 0.16), cy - int(r * 0.09),
                       cx + int(r * 0.16), cy + int(r * 0.09)], alpha)


def mouth_for(draw, emotion, pal):
    hx, hy = HEAD
    r = HEAD_R
    y = hy + int(r * 0.55)
    stroke = stroke_color(pal)
    if emotion in ("hi", "ok", "yes", "thanks", "bye"):
        draw.arc([hx - int(r * 0.22), y - int(r * 0.22),
                  hx + int(r * 0.22), y + int(r * 0.18)], start=20, end=160,
                 fill=stroke, width=STROKE)
    elif emotion == "love":
        draw.arc([hx - int(r * 0.30), y - int(r * 0.24),
                  hx + int(r * 0.30), y + int(r * 0.22)], start=15, end=165,
                 fill=stroke, width=STROKE)
    elif emotion in ("haha", "party"):
        ellipse(draw, [hx - int(r * 0.26), y - int(r * 0.06),
                       hx + int(r * 0.26), y + int(r * 0.30)], (155, 62, 74, 255), stroke)
        ellipse(draw, [hx - int(r * 0.12), y + int(r * 0.14),
                       hx + int(r * 0.12), y + int(r * 0.30)], (240, 130, 140, 255))
    elif emotion == "wow":
        ellipse(draw, [hx - int(r * 0.16), y - int(r * 0.10),
                       hx + int(r * 0.16), y + int(r * 0.26)], (155, 62, 74, 255), stroke)
    elif emotion in ("sad", "shy", "think"):
        draw.arc([hx - int(r * 0.22), y - int(r * 0.05),
                  hx + int(r * 0.22), y + int(r * 0.24)], start=200, end=340,
                 fill=stroke, width=STROKE)
    elif emotion == "cry":
        draw.arc([hx - int(r * 0.26), y - int(r * 0.02),
                  hx + int(r * 0.26), y + int(r * 0.30)], start=200, end=340,
                 fill=stroke, width=STROKE * 2)
    elif emotion == "angry":
        draw.line([(hx - int(r * 0.20), y + int(r * 0.14)),
                   (hx + int(r * 0.20), y + int(r * 0.14))],
                  fill=stroke, width=STROKE * 2)
        draw.line([(hx - int(r * 0.10), y), (hx - int(r * 0.10), y + int(r * 0.24))],
                  fill=stroke, width=STROKE)
        draw.line([(hx + int(r * 0.10), y), (hx + int(r * 0.10), y + int(r * 0.24))],
                  fill=stroke, width=STROKE)
    elif emotion == "no":
        wavy = [(hx - int(r * 0.24) + i * int(r * 0.12),
                 y + (int(r * 0.08) if i % 2 == 0 else -int(r * 0.08)))
                for i in range(5)]
        draw.line(wavy, fill=stroke, width=STROKE * 2, joint="curve")
    elif emotion == "sleep":
        ellipse(draw, [hx - int(r * 0.10), y + int(r * 0.10),
                       hx + int(r * 0.10), y + int(r * 0.20)], (155, 62, 74, 255), stroke)


def draw_props(draw, emotion, pal):
    hx, hy = HEAD
    r = HEAD_R
    stroke = stroke_color(pal)
    red = (236, 84, 96, 255)
    if emotion == "hi":
        # raised waving paw with motion arcs
        px, py = hx + int(r * 1.15), hy - int(r * 0.35)
        ellipse(draw, [px - int(r * 0.16), py - int(r * 0.16),
                       px + int(r * 0.16), py + int(r * 0.16)], pal["fur"], stroke)
        for i, rad in enumerate((int(r * 1.5), int(r * 1.75))):
            draw.arc([px - rad, py - rad, px + rad, py + rad],
                     start=300, end=80, fill=stroke, width=STROKE)
    elif emotion == "love":
        heart(draw, hx - int(r * 0.9), hy - int(r * 1.5), int(r * 0.22), red, stroke)
        heart(draw, hx + int(r * 0.95), hy - int(r * 1.25), int(r * 0.16), red, stroke)
        heart(draw, hx + int(r * 0.55), hy - int(r * 1.85), int(r * 0.13), red, stroke)
    elif emotion == "haha":
        for side in (-1, 1):
            ex = hx + side * int(r * 0.55)
            tear = [(ex, EYE_Y + int(r * 0.18)),
                    (ex - int(r * 0.08), EYE_Y + int(r * 0.34)),
                    (ex + int(r * 0.08), EYE_Y + int(r * 0.34))]
            poly(draw, tear, (120, 200, 252, 255), stroke)
    elif emotion == "wow":
        sparkle(draw, hx - int(r * 1.05), hy - int(r * 1.3), int(r * 0.22), (255, 214, 102, 255), stroke)
        sparkle(draw, hx + int(r * 1.1), hy - int(r * 0.95), int(r * 0.15), (255, 214, 102, 255), stroke)
    elif emotion == "sad":
        tear_drop(draw, hx + int(r * 0.62), EYE_Y + int(r * 0.38), int(r * 0.12), (120, 200, 252, 255), stroke)
    elif emotion == "cry":
        for side in (-1, 1):
            ex = hx + side * EYE_DX
            draw.polygon([(ex - int(r * 0.08), EYE_Y + int(r * 0.14)),
                          (ex + int(r * 0.08), EYE_Y + int(r * 0.14)),
                          (ex + side * int(r * 0.18), EYE_Y + int(r * 1.05)),
                          (ex + side * int(r * 0.02), EYE_Y + int(r * 0.9))],
                         fill=(120, 200, 252, 255), outline=stroke)
    elif emotion == "angry":
        for side in (-1, 1):
            sx = hx + side * int(r * 1.0)
            sy = hy - int(r * 1.1)
            draw.arc([sx - int(r * 0.25), sy - int(r * 0.25),
                      sx + int(r * 0.25), sy + int(r * 0.25)],
                     start=250 if side < 0 else 290, end=340 if side < 0 else 80,
                     fill=(150, 150, 160, 255), width=STROKE)
    elif emotion == "shy":
        for side in (-1, 1):
            px = hx + side * int(r * 0.42)
            py = hy + int(r * 0.55)
            ellipse(draw, [px - int(r * 0.26), py - int(r * 0.20),
                           px + int(r * 0.26), py + int(r * 0.20)], pal["fur"], stroke)
    elif emotion == "ok":
        px, py = hx + int(r * 1.1), hy - int(r * 0.1)
        ellipse(draw, [px - int(r * 0.14), py - int(r * 0.14),
                       px + int(r * 0.14), py + int(r * 0.14)], pal["fur"], stroke)
        draw.line([(px, py - int(r * 0.02)), (px, py - int(r * 0.3))],
                  fill=stroke, width=int(STROKE * 1.6))
    elif emotion == "no":
        for side in (-1, 1):
            nx = hx + side * int(r * 0.9)
            ny = hy + int(r * 0.35)
            d = int(r * 0.16)
            draw.line([(nx - d, ny - d), (nx + d, ny + d)], fill=red, width=STROKE * 2)
            draw.line([(nx - d, ny + d), (nx + d, ny - d)], fill=red, width=STROKE * 2)
    elif emotion == "think":
        for i, (ox, oy, s) in enumerate(((-int(r * 0.5), int(r * 1.25), int(r * 0.07)),
                                         (-int(r * 0.8), int(r * 1.55), int(r * 0.10)),
                                         (-int(r * 1.1), int(r * 1.9), int(r * 0.14)))):
            ellipse(draw, [hx + ox - s, hy - oy - s, hx + ox + s, hy - oy + s], stroke)
    elif emotion == "sleep":
        zzz(draw, hx + int(r * 0.7), hy - int(r * 1.1), int(r * 0.20), stroke)
        zzz(draw, hx + int(r * 1.05), hy - int(r * 1.5), int(r * 0.26), stroke)
    elif emotion == "party":
        # cone hat
        poly(draw, [(hx, hy - int(r * 1.75)),
                    (hx - int(r * 0.45), hy - int(r * 0.85)),
                    (hx + int(r * 0.45), hy - int(r * 0.85))],
             (240, 108, 170, 255), stroke)
        ellipse(draw, [hx - int(r * 0.08), hy - int(r * 1.82),
                       hx + int(r * 0.08), hy - int(r * 1.66)], (255, 214, 102, 255), stroke)
        confetti = [(0.2, 0.18, (255, 120, 140)), (0.8, 0.15, (120, 190, 255)),
                    (0.12, 0.55, (255, 214, 102)), (0.9, 0.6, (150, 230, 160))]
        for fx, fy, col in confetti:
            cx, cy = int(CANVAS * fx), int(CANVAS * fy)
            ellipse(draw, [cx - int(r * 0.06), cy - int(r * 0.06),
                           cx + int(r * 0.06), cy + int(r * 0.06)], (*col, 255))
    elif emotion == "thanks":
        heart(draw, hx, hy - int(r * 1.55), int(r * 0.16), red, stroke)
    elif emotion == "bye":
        px, py = hx - int(r * 1.15), hy - int(r * 0.3)
        ellipse(draw, [px - int(r * 0.15), py - int(r * 0.15),
                       px + int(r * 0.15), py + int(r * 0.15)], pal["fur"], stroke)
        for i, rad in enumerate((int(r * 1.45), int(r * 1.7))):
            draw.arc([px - rad, py - rad, px + rad, py + rad],
                     start=100, end=240, fill=stroke, width=STROKE)


def sparkle(draw, cx, cy, size, fill, outline):
    poly(draw, [(cx, cy - size), (cx + int(size * 0.3), cy - int(size * 0.3)),
                (cx + size, cy), (cx + int(size * 0.3), cy + int(size * 0.3)),
                (cx, cy + size), (cx - int(size * 0.3), cy + int(size * 0.3)),
                (cx - size, cy), (cx - int(size * 0.3), cy - int(size * 0.3))],
         fill, outline)


def tear_drop(draw, cx, cy, size, fill, outline):
    poly(draw, [(cx, cy - size * 2), (cx - size, cy), (cx + size, cy)],
         fill, outline)
    ellipse(draw, [cx - size, cy - size, cx + size, cy + size], fill, outline)


def zzz(draw, cx, cy, size, stroke):
    w = max(STROKE * 2, int(size * 0.3))
    draw.line([(cx - size, cy - size), (cx + size, cy - size), (cx - size, cy + size),
               (cx + size, cy + size)], fill=stroke, width=w, joint="curve")


def draw_pack_cloud(draw, pal):
    if not pal.get("cloud"):
        return
    hx, hy = HEAD
    for ox, oy, s in ((-0.55, -1.05, 0.28), (0.5, -1.2, 0.34), (-0.15, -1.35, 0.22)):
        cx, cy = hx + int(HEAD_R * ox), hy + int(HEAD_R * oy)
        r = int(HEAD_R * s)
        ellipse(draw, [cx - r, cy - r, cx + r, cy + r], pal["cloud"])


def draw_sticker(pack, sticker):
    pal = PALETTES[pack]
    img = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    draw_pack_cloud(draw, pal)
    draw_ears(draw, pack, pal)
    hx, hy = HEAD
    ellipse(draw, [hx - HEAD_R, hy - HEAD_R, hx + HEAD_R, hy + HEAD_R],
            pal["fur"], stroke_color(pal))
    if pack == "gc-cun-con" and pal.get("patch"):
        ellipse(draw, [hx - int(HEAD_R * 0.62), hy - int(HEAD_R * 0.7),
                       hx + int(HEAD_R * 0.1), hy - int(HEAD_R * 0.1)], pal["patch"])
    draw_body(draw, pack, pal)
    draw_face_extra(draw, pack, pal)
    draw_eyes(draw, eyes_style(sticker), pal)
    draw_blush(draw, pal, strong=sticker in ("shy", "angry", "love"))
    mouth_for(draw, sticker, pal)
    draw_props(draw, sticker, pal)

    # White die-cut outline from the art's own alpha.
    alpha = img.getchannel("A").filter(ImageFilter.MaxFilter(int(CANVAS * 0.026) | 1))
    outline = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    white = Image.new("RGBA", (CANVAS, CANVAS), (255, 255, 255, 255))
    outline.paste(white, (0, 0), alpha)
    final = Image.alpha_composite(outline, img)
    return final.resize((512, 512), Image.LANCZOS)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, help="output directory for <pack>/<sticker>.png")
    args = parser.parse_args()

    out = Path(args.out)
    made = 0
    for pack in PACK_IDS:
        pack_dir = out / pack
        pack_dir.mkdir(parents=True, exist_ok=True)
        for sticker in STICKER_IDS:
            image = draw_sticker(pack, sticker)
            image.save(pack_dir / f"{sticker}.png")
            made += 1
        print(f"{pack}: 16 stickers drawn")
    print(f"drew {made} stickers into {out}")


if __name__ == "__main__":
    main()
