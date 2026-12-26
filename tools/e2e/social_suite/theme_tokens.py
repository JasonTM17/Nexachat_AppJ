"""Expected NexaChat web tokens for source and rendered checks."""

from __future__ import annotations

import re
from collections.abc import Mapping
from typing import Any

from .client import check


WEB_CANVAS = "#f6f6f7"
WEB_PRIMARY = "#733f68"
WEB_PRIMARY_TONAL = "#f3e9f1"
WEB_INK = "#17171c"
ADMIN_CANVAS = "#f4f4f6"
ADMIN_DARK_CANVAS = "#0b0c0f"
ADMIN_DARK_PRIMARY = "#9c5490"
ADMIN_DARK_CONTAINER = "#241b25"
PUBLIC_DARK_CANVAS = "#0e0f12"
SOCIAL_CANVAS = "#f6f6f7"
SOCIAL_PRIMARY = "#7a3e70"
SOCIAL_PRIMARY_TONAL = "#e8c9dc"
SOCIAL_INK = "#18181b"
TEXT_FONT = "Source Sans 3"
CARD_RADIUS = "12px"
SOCIAL_CARD_RADIUS = "18px"
CONTROL_RADIUS = "8px"


def ensure_social_theme(page: Any, scheme: str) -> None:
    """Switches Social out of its forced-light default when auditing dark mode."""
    if scheme != "dark" or page.get_attribute("html", "data-theme") == "dark":
        return
    if not page.locator("#theme-toggle").is_visible():
        page.locator("#settings-trigger").click()
    page.locator("#theme-toggle").click()
    if page.locator("#settings-disclosure").get_attribute("open") is not None:
        page.locator("#settings-trigger").click()


SOCIAL_PALETTE = {
    "light": {"--canvas": SOCIAL_CANVAS, "--primary": SOCIAL_PRIMARY,
              "--primary-tonal": SOCIAL_PRIMARY_TONAL, "--accent": "#1d6f5a"},
    "dark": {"--canvas": "#0c0d10", "--primary": "#dea5d0",
             "--primary-tonal": "#3a2236", "--accent": "#7fd4b6"},
}

SOCIAL_SURFACES = {
    "light": {
        "--surface-lowest": "#ffffff",
        "--surface-low": "#f1f1f4",
        "--surface-container": "#eaeaf0",
        "--surface-high": "#e1e2e8",
        "--surface-highest": "#d6d7de",
    },
    "dark": {
        "--surface-lowest": "#111216",
        "--surface-low": "#16171c",
        "--surface-container": "#1c1e24",
        "--surface-high": "#252831",
        "--surface-highest": "#2f323d",
    },
}

ADMIN_TOKENS = {
    "--bg": (ADMIN_CANVAS, ADMIN_DARK_CANVAS),
    "--primary": (WEB_PRIMARY, ADMIN_DARK_PRIMARY),
    "--container": (WEB_PRIMARY_TONAL, ADMIN_DARK_CONTAINER),
    "--radius": (CARD_RADIUS,),
    "--radius-control": (CONTROL_RADIUS,),
}
PUBLIC_TOKENS = {
    "--bg-color": (WEB_CANVAS, PUBLIC_DARK_CANVAS),
    "--primary": ("#733f68", "#f4b2e2"),
}


def check_css_tokens(css: str, section: str, expected: Mapping[str, tuple[str, ...]]) -> None:
    """Check declarations, excluding matching values from comments and other properties."""
    css = re.sub(r"/\*.*?\*/", "", css, flags=re.DOTALL)
    for token, values in expected.items():
        found = {" ".join(value.split()).lower()
                 for value in re.findall(rf"(?m)(?:^|[{{;])\s*{re.escape(token)}\s*:\s*([^;}}]+)", css)}
        for value in values:
            check(value in found, f"{section} missing {token}: {value}")


def check_social_palette(css: str) -> None:
    check_css_tokens(
        css, "Social",
        {token: (light, SOCIAL_PALETTE["dark"][token]) for token, light in SOCIAL_PALETTE["light"].items()},
    )
