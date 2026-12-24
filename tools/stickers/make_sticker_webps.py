#!/usr/bin/env python3
"""Convert raw sticker art into the bundled WebP assets.

Source layout:  <src>/<packId>/<stickerId>.<png|jpg|jpeg|webp>
Target layout:  android/app/src/main/assets/stickers/<packId>/<stickerId>.webp
                android/app/src/main/assets/stickers/<packId>/cover.webp

Every image is center-cropped to a square, resized to --size and saved as
lossy WebP at --quality. `cover.webp` is copied from the pack's `hi` sticker
(or the first sticker found when `hi` is absent).

The pack and sticker id lists mirror StickerCatalog.java
(android/app/src/main/java/com/nexachat/feature/chat/sticker/model/StickerCatalog.java).
Keep both in sync when the catalog changes.

Usage:
    python tools/stickers/make_sticker_webps.py --src <raw-dir> [--size 384] [--quality 85]
"""

from __future__ import annotations

import argparse
import shutil
import sys
from pathlib import Path

from PIL import Image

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

RAW_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp"}


def repo_root() -> Path:
    here = Path(__file__).resolve()
    for parent in here.parents:
        if (parent / "android" / "app" / "build.gradle").is_file():
            return parent
    raise SystemExit("Run from the NexaChat repository (android/app/build.gradle not found)")


def convert_one(raw_path: Path, target_path: Path, size: int, quality: int) -> int:
    with Image.open(raw_path) as image:
        image = image.convert("RGBA")
        width, height = image.size
        side = min(width, height)
        left = (width - side) // 2
        top = (height - side) // 2
        square = image.crop((left, top, left + side, top + side))
        final = square.resize((size, size), Image.LANCZOS)
        final.save(target_path, "WEBP", quality=quality, method=6)
    return target_path.stat().st_size


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--src", required=True, help="directory holding <packId>/<stickerId>.<ext> raw art")
    parser.add_argument("--size", type=int, default=384, help="square output pixel size (default 384)")
    parser.add_argument("--quality", type=int, default=85, help="WebP quality (default 85)")
    args = parser.parse_args()

    src = Path(args.src)
    if not src.is_dir():
        raise SystemExit(f"source directory not found: {src}")
    dest = repo_root() / "android" / "app" / "src" / "main" / "assets" / "stickers"

    converted = 0
    total_bytes = 0
    missing: list[str] = []
    for pack_id in PACK_IDS:
        pack_src = src / pack_id
        pack_dest = dest / pack_id
        pack_dest.mkdir(parents=True, exist_ok=True)
        pack_bytes = 0
        pack_count = 0
        cover_source = None
        for sticker_id in STICKER_IDS:
            raw = None
            for ext in RAW_EXTENSIONS:
                candidate = pack_src / f"{sticker_id}{ext}"
                if candidate.is_file():
                    raw = candidate
                    break
            if raw is None:
                missing.append(f"{pack_id}/{sticker_id}")
                continue
            if cover_source is None or sticker_id == "hi":
                cover_source = raw
            size_bytes = convert_one(raw, pack_dest / f"{sticker_id}.webp", args.size, args.quality)
            pack_count += 1
            pack_bytes += size_bytes
        if cover_source is not None:
            cover_path = pack_dest / "cover.webp"
            shutil.copyfile(pack_dest / "hi.webp" if (pack_dest / "hi.webp").is_file()
                            else pack_dest / f"{Path(cover_source).stem}.webp", cover_path)
            pack_bytes += cover_path.stat().st_size
        converted += pack_count
        total_bytes += pack_bytes
        print(f"{pack_id}: {pack_count}/16 stickers, {pack_bytes / 1024:.0f} KiB")

    print(f"converted {converted} stickers (+covers) totaling {total_bytes / 1024:.0f} KiB")
    if missing:
        print("MISSING (degrades to [Sticker] fallback in-app):", ", ".join(missing))
        return 1
    print("catalog complete: 6 packs x 16 stickers + covers")
    return 0


if __name__ == "__main__":
    sys.exit(main())
