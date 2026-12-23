#!/usr/bin/env python3
"""Generate rich avatar images, feed photos, and vertical MP4 Shorts for NexaChat demos."""

from __future__ import annotations

import subprocess
import tempfile
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

ASSETS_DIR = Path(__file__).resolve().parent / "assets"
AVATARS_DIR = ASSETS_DIR / "avatars"
PHOTOS_DIR = ASSETS_DIR / "photos"
VIDEOS_DIR = ASSETS_DIR / "videos"

AVATAR_SVG_CARDS: dict[str, str] = {
    "bao_chau": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#f9dfd2"/>
      <stop offset="52%" stop-color="#f0b695"/>
      <stop offset="100%" stop-color="#c96f4b"/>
    </linearGradient>
    <radialGradient id="sun" cx="0.72" cy="0.24" r="0.55">
      <stop offset="0%" stop-color="#fff8ea" stop-opacity="0.92"/>
      <stop offset="100%" stop-color="#fff8ea" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="metal" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#f3efe9"/>
      <stop offset="100%" stop-color="#d2c8bc"/>
    </linearGradient>
    <radialGradient id="lens" cx="0.42" cy="0.4" r="0.6">
      <stop offset="0%" stop-color="#6f537a"/>
      <stop offset="55%" stop-color="#2d1f36"/>
      <stop offset="100%" stop-color="#140d19"/>
    </radialGradient>
  </defs>
  <rect width="512" height="512" fill="url(#bg)"/>
  <rect width="512" height="512" fill="url(#sun)"/>
  <!-- Foliage shadows -->
  <path d="M-20 420 C60 320, 140 310, 170 430 C110 470, 20 490, -20 420Z" fill="#5e7c58" opacity="0.42"/>
  <path d="M350 90 C420 40, 495 55, 525 135 C475 185, 395 160, 350 90Z" fill="#4f6e49" opacity="0.38"/>
  <circle cx="425" cy="95" r="70" fill="#708f64" opacity="0.35"/>
  <!-- Rangefinder camera -->
  <g transform="translate(86, 148)">
    <rect x="64" y="-20" width="68" height="24" rx="8" fill="#bfb4a7"/>
    <rect x="248" y="-14" width="38" height="18" rx="6" fill="#d9cfc4"/>
    <rect x="0" y="0" width="340" height="218" rx="34" fill="#2b252a" stroke="#181317" stroke-width="4"/>
    <rect x="0" y="0" width="340" height="56" rx="28" fill="url(#metal)"/>
    <rect x="0" y="28" width="340" height="28" fill="url(#metal)"/>
    <rect x="28" y="14" width="54" height="26" rx="8" fill="#241c24"/>
    <rect x="34" y="19" width="22" height="16" rx="4" fill="#9bc7d4" opacity="0.75"/>
    <circle cx="294" cy="27" r="10" fill="#b45a3c"/>
    <circle cx="170" cy="126" r="76" fill="#ded7cd" stroke="#b9afa2" stroke-width="6"/>
    <circle cx="170" cy="126" r="58" fill="url(#lens)"/>
    <circle cx="170" cy="126" r="34" fill="#17101c" stroke="#7b5880" stroke-width="3"/>
    <circle cx="154" cy="108" r="13" fill="#ffffff" opacity="0.45"/>
    <circle cx="188" cy="144" r="6" fill="#e6a8d7" opacity="0.6"/>
  </g>
</svg>""",
    "hai_dang": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#2b1735"/>
      <stop offset="45%" stop-color="#7c3e68"/>
      <stop offset="78%" stop-color="#e3885c"/>
      <stop offset="100%" stop-color="#f7c87d"/>
    </linearGradient>
    <radialGradient id="glow" cx="0.5" cy="0.56" r="0.42">
      <stop offset="0%" stop-color="#fff4cc" stop-opacity="0.95"/>
      <stop offset="55%" stop-color="#f9af6a" stop-opacity="0.45"/>
      <stop offset="100%" stop-color="#e3885c" stop-opacity="0"/>
    </radialGradient>
  </defs>
  <rect width="512" height="512" fill="url(#sky)"/>
  <circle cx="256" cy="278" r="190" fill="url(#glow)"/>
  <circle cx="256" cy="272" r="56" fill="#fff6d6" opacity="0.95"/>
  <!-- Misty mountains -->
  <path d="M0 328 Q115 268 235 308 T512 288 L512 512 L0 512 Z" fill="#4f294d" opacity="0.72"/>
  <path d="M0 368 Q155 312 310 358 T512 338 L512 512 L0 512 Z" fill="#2e1730" opacity="0.9"/>
  <!-- Acoustic guitar silhouette & soundhole motif -->
  <g transform="translate(256, 360)">
    <path d="M-86 155 C-94 70, -52 24, -46 -12 C-42 -42, -56 -72, -32 -100 C-10 -122, 10 -122, 32 -100 C56 -72, 42 -42, 46 -12 C52 24, 94 70, 86 155 Z" fill="#1b0d1d"/>
    <rect x="-13" y="-295" width="26" height="220" rx="4" fill="#29142b"/>
    <circle cx="0" cy="-16" r="28" fill="#f3b278" opacity="0.88"/>
    <circle cx="0" cy="-16" r="22" fill="#160a18"/>
    <line x1="-6" y1="-295" x2="-6" y2="95" stroke="#fff3de" stroke-width="1.3" opacity="0.55"/>
    <line x1="0" y1="-295" x2="0" y2="95" stroke="#fff3de" stroke-width="1.3" opacity="0.62"/>
    <line x1="6" y1="-295" x2="6" y2="95" stroke="#fff3de" stroke-width="1.3" opacity="0.55"/>
  </g>
</svg>""",
    "thao_vy": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="wall" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#f7efe8"/>
      <stop offset="60%" stop-color="#ead7df"/>
      <stop offset="100%" stop-color="#d8bfd1"/>
    </linearGradient>
    <linearGradient id="vase" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#fcf9f5"/>
      <stop offset="65%" stop-color="#e3d5ca"/>
      <stop offset="100%" stop-color="#c8b3a6"/>
    </linearGradient>
    <linearGradient id="bowl" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#9e5a88"/>
      <stop offset="100%" stop-color="#6c345b"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" fill="url(#wall)"/>
  <polygon points="0,0 245,0 60,512 0,512" fill="#fffdf9" opacity="0.48"/>
  <rect x="0" y="392" width="512" height="120" fill="#dfc9bc"/>
  <!-- Eucalyptus stems -->
  <path d="M250 240 Q235 150 212 85" stroke="#536e55" stroke-width="5" fill="none" stroke-linecap="round"/>
  <path d="M256 240 Q278 156 312 100" stroke="#5e7a60" stroke-width="4.5" fill="none" stroke-linecap="round"/>
  <ellipse cx="204" cy="118" rx="22" ry="13" transform="rotate(-32 204 118)" fill="#779578"/>
  <ellipse cx="232" cy="148" rx="20" ry="12" transform="rotate(24 232 148)" fill="#628064"/>
  <ellipse cx="294" cy="134" rx="22" ry="13" transform="rotate(-22 294 134)" fill="#7c9c7d"/>
  <ellipse cx="272" cy="172" rx="19" ry="11" transform="rotate(30 272 172)" fill="#6b8a6c"/>
  <ellipse cx="215" cy="82" rx="17" ry="11" transform="rotate(14 215 82)" fill="#8aa98b"/>
  <!-- Artisan speckled ceramic vase -->
  <path d="M222 232 L290 232 L298 256 C324 294 328 362 296 402 L216 402 C184 362 188 294 214 256 Z" fill="url(#vase)"/>
  <ellipse cx="256" cy="232" rx="34" ry="8" fill="#baa597"/>
  <!-- Plum ceramic bowl beside -->
  <path d="M308 356 Q312 414 366 414 Q420 414 424 356 Z" fill="url(#bowl)"/>
  <ellipse cx="366" cy="356" rx="58" ry="10" fill="#b779a2"/>
  <!-- Subtle stoneware speckles -->
  <g fill="#7d6458" opacity="0.38">
    <circle cx="240" cy="295" r="2.2"/><circle cx="274" cy="322" r="2.5"/><circle cx="232" cy="352" r="1.9"/>
    <circle cx="264" cy="276" r="1.8"/><circle cx="286" cy="368" r="2.2"/><circle cx="252" cy="382" r="1.6"/>
  </g>
</svg>""",
    "an": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="g1" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#8b4274"/>
      <stop offset="100%" stop-color="#3c1a36"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" fill="url(#g1)"/>
  <circle cx="256" cy="186" r="78" fill="#f7e3d4"/>
  <path d="M180 178 C182 115, 330 115, 332 178 C312 146, 200 146, 180 178Z" fill="#231424"/>
  <path d="M118 446 C126 335, 386 335, 394 446 Z" fill="#f6eff3"/>
  <circle cx="256" cy="256" r="240" fill="none" stroke="#ffffff" stroke-opacity="0.16" stroke-width="10"/>
</svg>""",
    "binh": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="g2" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#2c6b6f"/>
      <stop offset="100%" stop-color="#17383e"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" fill="url(#g2)"/>
  <circle cx="256" cy="186" r="76" fill="#f2d2be"/>
  <path d="M178 168 C184 102, 328 102, 334 168 C302 142, 210 142, 178 168Z" fill="#1b2024"/>
  <path d="M116 446 C126 332, 386 332, 396 446 Z" fill="#d9ecec"/>
  <circle cx="256" cy="256" r="240" fill="none" stroke="#ffffff" stroke-opacity="0.16" stroke-width="10"/>
</svg>""",
    "chi": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="g3" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#c96b70"/>
      <stop offset="100%" stop-color="#5d2336"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" fill="url(#g3)"/>
  <ellipse cx="256" cy="212" rx="110" ry="125" fill="#21121d"/>
  <circle cx="256" cy="188" r="72" fill="#f8decb"/>
  <path d="M184 176 C204 128, 308 128, 328 176 C290 155, 220 155, 184 176Z" fill="#21121d"/>
  <path d="M122 446 C134 338, 378 338, 390 446 Z" fill="#fdeef0"/>
</svg>""",
    "dung": """
<svg viewBox="0 0 512 512" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="g4" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#4e5d94"/>
      <stop offset="100%" stop-color="#222a4d"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" fill="url(#g4)"/>
  <circle cx="256" cy="188" r="76" fill="#ecc7b0"/>
  <path d="M178 166 C188 106, 324 106, 334 166 C296 144, 216 144, 178 166Z" fill="#171b26"/>
  <rect x="206" y="172" width="42" height="26" rx="8" fill="none" stroke="#1f2538" stroke-width="5"/>
  <rect x="264" y="172" width="42" height="26" rx="8" fill="none" stroke="#1f2538" stroke-width="5"/>
  <line x1="248" y1="184" x2="264" y2="184" stroke="#1f2538" stroke-width="5"/>
  <path d="M116 446 C126 334, 386 334, 396 446 Z" fill="#e8ecfa"/>
</svg>""",
}

VERTICAL_SCENE_SVGS: dict[str, str] = {
    "dalat_sunset": """
<svg viewBox="0 0 720 1280" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="dsky" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#191025"/>
      <stop offset="32%" stop-color="#53284f"/>
      <stop offset="62%" stop-color="#b7556b"/>
      <stop offset="86%" stop-color="#efa06b"/>
      <stop offset="100%" stop-color="#fde0a1"/>
    </linearGradient>
    <radialGradient id="dsun" cx="0.5" cy="0.54" r="0.38">
      <stop offset="0%" stop-color="#fff8dd" stop-opacity="0.95"/>
      <stop offset="45%" stop-color="#ffb873" stop-opacity="0.45"/>
      <stop offset="100%" stop-color="#b7556b" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="mist" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#f7c8a4" stop-opacity="0"/>
      <stop offset="50%" stop-color="#f7c8a4" stop-opacity="0.22"/>
      <stop offset="100%" stop-color="#3a1c3b" stop-opacity="0"/>
    </linearGradient>
  </defs>
  <rect width="720" height="1280" fill="url(#dsky)"/>
  <circle cx="360" cy="675" r="340" fill="url(#dsun)"/>
  <circle cx="360" cy="655" r="96" fill="#fff8de" opacity="0.94"/>
  <path d="M0 720 Q180 650 385 705 T720 690 L720 1280 L0 1280 Z" fill="#4f274e" opacity="0.72"/>
  <rect x="0" y="690" width="720" height="160" fill="url(#mist)"/>
  <path d="M0 805 Q170 742 340 792 T720 770 L720 1280 L0 1280 Z" fill="#321735" opacity="0.88"/>
  <path d="M0 910 Q235 845 470 900 T720 880 L720 1280 L0 1280 Z" fill="#1b0c1e"/>
  <!-- Soft firefly / starlight bokeh -->
  <g fill="#ffe8ba" opacity="0.58">
    <circle cx="140" cy="240" r="3.5"/><circle cx="585" cy="195" r="4"/><circle cx="490" cy="340" r="2.8"/>
    <circle cx="230" cy="430" r="4.5"/><circle cx="610" cy="510" r="3"/><circle cx="110" cy="560" r="5"/>
    <circle cx="520" cy="790" r="7" opacity="0.28"/><circle cx="185" cy="860" r="9" opacity="0.22"/>
  </g>
</svg>""",
    "pottery_craft": """
<svg viewBox="0 0 720 1280" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="pwall" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#f6ebe2"/>
      <stop offset="55%" stop-color="#e8d0db"/>
      <stop offset="100%" stop-color="#caa6be"/>
    </linearGradient>
    <linearGradient id="pshelf" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stop-color="#d4b39b"/>
      <stop offset="100%" stop-color="#9e7459"/>
    </linearGradient>
    <radialGradient id="pradiant" cx="0.3" cy="0.3" r="0.65">
      <stop offset="0%" stop-color="#fffdf8" stop-opacity="0.72"/>
      <stop offset="100%" stop-color="#fffdf8" stop-opacity="0"/>
    </radialGradient>
  </defs>
  <rect width="720" height="1280" fill="url(#pwall)"/>
  <rect width="720" height="1280" fill="url(#pradiant)"/>
  <polygon points="0,0 440,0 135,1280 0,1280" fill="#fffaf3" opacity="0.45"/>
  <rect x="0" y="795" width="720" height="485" fill="url(#pshelf)"/>
  <!-- Foliage branch -->
  <path d="M325 560 Q285 375 230 225" stroke="#536b54" stroke-width="8" fill="none" stroke-linecap="round"/>
  <path d="M342 560 Q388 390 455 250" stroke="#627c63" stroke-width="7" fill="none" stroke-linecap="round"/>
  <ellipse cx="222" cy="300" rx="34" ry="20" transform="rotate(-30 222 300)" fill="#789678"/>
  <ellipse cx="285" cy="365" rx="32" ry="18" transform="rotate(24 285 365)" fill="#607e61"/>
  <ellipse cx="424" cy="332" rx="34" ry="20" transform="rotate(-24 424 332)" fill="#81a182"/>
  <ellipse cx="378" cy="410" rx="30" ry="18" transform="rotate(28 378 410)" fill="#69896a"/>
  <!-- Tall ceramic pitcher -->
  <path d="M278 530 L398 530 L414 585 C464 655 466 775 414 845 L262 845 C210 775 212 655 262 585 Z" fill="#f7f1e9"/>
  <ellipse cx="338" cy="530" rx="60" ry="14" fill="#d7c5b7"/>
  <!-- Stacked ceramic cups -->
  <path d="M448 748 Q455 855 545 855 Q635 855 642 748 Z" fill="#7c3e68"/>
  <ellipse cx="545" cy="748" rx="97" ry="16" fill="#a86894"/>
  <path d="M98 785 Q104 865 178 865 Q252 865 258 785 Z" fill="#d8a27c"/>
  <ellipse cx="178" cy="785" rx="80" ry="13" fill="#ebbc99"/>
</svg>""",
}


def render_svg_to_jpg(page, svg_markup: str, width: int, height: int, out_path: Path, quality: int = 90) -> None:
    html = f"""<!doctype html><html><body style="margin:0;padding:0;overflow:hidden;width:{width}px;height:{height}px;">{svg_markup.replace('<svg ', f'<svg width="{width}" height="{height}" ')}</body></html>"""
    page.set_viewport_size({"width": width, "height": height})
    page.set_content(html, wait_until="load")
    with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as tmp:
        tmp_path = Path(tmp.name)
    try:
        page.screenshot(path=str(tmp_path))
        img = Image.open(tmp_path).convert("RGB")
        if img.size != (width, height):
            img = img.resize((width, height), Image.Resampling.LANCZOS)
        img.save(out_path, "JPEG", quality=quality, optimize=True, progressive=True)
    finally:
        tmp_path.unlink(missing_ok=True)


def center_crop_resize(src_path: Path, width: int, height: int, out_path: Path, quality: int = 90) -> None:
    img = Image.open(src_path).convert("RGB")
    src_w, src_h = img.size
    target_ratio = width / height
    src_ratio = src_w / src_h
    if src_ratio > target_ratio:
        new_w = int(round(src_h * target_ratio))
        left = (src_w - new_w) // 2
        img = img.crop((left, 0, left + new_w, src_h))
    elif src_ratio < target_ratio:
        new_h = int(round(src_w / target_ratio))
        top = (src_h - new_h) // 2
        img = img.crop((0, top, src_w, top + new_h))
    img = img.resize((width, height), Image.Resampling.LANCZOS)
    img.save(out_path, "JPEG", quality=quality, optimize=True, progressive=True)


def make_ken_burns_short(
    still_path: Path,
    out_mp4: Path,
    duration_sec: int,
    chord_freqs: tuple[float, float, float],
    pan_mode: str = "zoom_in",
) -> None:
    fps = 30
    total_frames = duration_sec * fps
    denom = max(1, total_frames - 1)
    if pan_mode == "zoom_in":
        zp = f"zoompan=z='1+0.09*on/{denom}':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d={total_frames}:s=540x960:fps={fps}"
    elif pan_mode == "drift_up":
        zp = f"zoompan=z='1.08':x='iw/2-(iw/zoom/2)':y='(ih-ih/zoom)*(1-on/{denom})':d={total_frames}:s=540x960:fps={fps}"
    else:
        zp = f"zoompan=z='1.08':x='(iw-iw/zoom)*(on/{denom})':y='ih/2-(ih/zoom/2)':d={total_frames}:s=540x960:fps={fps}"

    f1, f2, f3 = chord_freqs
    audio_expr = (
        f"aevalsrc=(0.06*sin(2*PI*{f1}*t)+0.045*sin(2*PI*{f2}*t)+0.035*sin(2*PI*{f3}*t))"
        f"*(0.65+0.35*sin(2*PI*0.25*t)):s=44100:d={duration_sec}"
    )
    vf = (
        "scale=1080:1920:force_original_aspect_ratio=increase,"
        "crop=1080:1920,"
        f"{zp},"
        "vignette=PI/6,"
        f"fade=t=in:st=0:d=0.45,fade=t=out:st={max(0.5, duration_sec - 0.55):.2f}:d=0.55"
    )
    af = f"afade=t=in:st=0:d=0.5,afade=t=out:st={max(0.5, duration_sec - 0.6):.2f}:d=0.6"
    cmd = [
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
        "-i", str(still_path),
        "-f", "lavfi", "-i", audio_expr,
        "-vf", vf,
        "-af", af,
        "-c:v", "libx264", "-preset", "medium", "-crf", "25", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "96k", "-ac", "2",
        "-t", str(duration_sec),
        "-movflags", "+faststart", "-shortest",
        str(out_mp4),
    ]
    subprocess.run(cmd, check=True)


def main() -> None:
    AVATARS_DIR.mkdir(parents=True, exist_ok=True)
    PHOTOS_DIR.mkdir(parents=True, exist_ok=True)
    VIDEOS_DIR.mkdir(parents=True, exist_ok=True)

    # 1) Copy & normalize high-res Nano Banana masters (512x512 crisp avatars)
    # 1) Render bespoke vector avatars + vertical backdrop stills via Chromium Playwright
    with sync_playwright() as p:
        try:
            browser = p.chromium.launch(channel="chrome")
        except Exception:
            browser = p.chromium.launch()
        page = browser.new_page(device_scale_factor=2)
        for slug, svg in AVATAR_SVG_CARDS.items():
            render_svg_to_jpg(page, svg, 512, 512, AVATARS_DIR / f"{slug}.jpg", quality=90)
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            for name, svg in VERTICAL_SCENE_SVGS.items():
                render_svg_to_jpg(page, svg, 1080, 1920, tmp / f"{name}.jpg", quality=92)
            browser.close()

            center_crop_resize(tmp / "dalat_sunset.jpg", 720, 900, PHOTOS_DIR / "dalat_sunset.jpg", quality=88)
            center_crop_resize(tmp / "pottery_craft.jpg", 720, 900, PHOTOS_DIR / "pottery_craft.jpg", quality=88)

            matcha_src = AVATARS_DIR / "nhip_song_cham.jpg"
            cafe_src = AVATARS_DIR / "lan_anh.jpg"
            lake_src = AVATARS_DIR / "minh_khoa.jpg"
            for src, dest_name in (
                (matcha_src, "morning_matcha.jpg"),
                (cafe_src, "cafe_sunlight.jpg"),
                (lake_src, "golden_lakeside.jpg"),
            ):
                if src.exists():
                    center_crop_resize(src, 720, 900, PHOTOS_DIR / dest_name, quality=88)

            matcha_vert = tmp / "matcha_vert.jpg"
            cafe_vert = tmp / "cafe_vert.jpg"
            center_crop_resize(matcha_src if matcha_src.exists() else tmp / "pottery_craft.jpg", 1080, 1920, matcha_vert, quality=92)
            center_crop_resize(cafe_src if cafe_src.exists() else tmp / "dalat_sunset.jpg", 1080, 1920, cafe_vert, quality=92)

            # 2) Encode 4 smooth 7-second vertical H.264/AAC MP4 Shorts videos
            make_ken_burns_short(matcha_vert, VIDEOS_DIR / "breath_7s.mp4", 7, (261.63, 329.63, 440.00), "zoom_in")
            make_ken_burns_short(tmp / "dalat_sunset.jpg", VIDEOS_DIR / "dalat_sunset.mp4", 7, (220.00, 277.18, 329.63), "drift_up")
            make_ken_burns_short(cafe_vert, VIDEOS_DIR / "cafe_morning.mp4", 7, (293.66, 369.99, 440.00), "pan_right")
            make_ken_burns_short(tmp / "pottery_craft.jpg", VIDEOS_DIR / "pottery_craft.mp4", 7, (246.94, 311.13, 392.00), "zoom_in")

    print("Generated demo avatars, feed photos, and vertical Shorts MP4s cleanly:")
    for folder in (AVATARS_DIR, PHOTOS_DIR, VIDEOS_DIR):
        for item in sorted(folder.iterdir()):
            print(f"  {item.relative_to(ASSETS_DIR)} ({item.stat().st_size // 1024} KB)")


if __name__ == "__main__":
    main()
