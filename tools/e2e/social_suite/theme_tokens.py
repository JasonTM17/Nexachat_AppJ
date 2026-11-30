"""Expected NexaChat web tokens for source and rendered checks."""

from __future__ import annotations

import re
from collections.abc import Mapping

from .client import check


WEB_CANVAS = "#f7f3f7"
SOCIAL_CANVAS = "oklch(97% 0.008 333)"
TEXT_FONT = "Source Sans 3"
CARD_RADIUS = "12px"
CONTROL_RADIUS = "8px"

SOCIAL_PALETTE = {
    "light": {"--canvas": SOCIAL_CANVAS, "--primary": "#733f68",
              "--primary-tonal": "#fcd7f4", "--accent": "#246b57"},
    "dark": {"--canvas": "#151316", "--primary": "#f4b2e2",
             "--primary-tonal": "#67355d", "--accent": "#8cd6b7"},
}

SOCIAL_SURFACES = {
    "light": {
        "--surface-lowest": "oklch(99.7% 0.004 333)",
        "--surface-low": "oklch(96% 0.012 333)",
        "--surface-container": "oklch(94% 0.015 333)",
        "--surface-high": "oklch(95% 0.012 333)",
        "--surface-highest": "oklch(90% 0.019 333)",
    },
    "dark": {
        "--surface-lowest": "#100d11",
        "--surface-low": "#1d1b1e",
        "--surface-container": "#211f22",
        "--surface-high": "#2c292d",
        "--surface-highest": "#383337",
    },
}

ADMIN_TOKENS = {
    "--bg": (WEB_CANVAS, "#151316"),
    "--primary": ("#733f68", "#f4b2e2"),
    "--container": ("#fcd7f4", "#67355d"),
    "--radius": (CARD_RADIUS,),
    "--radius-control": (CONTROL_RADIUS,),
}
PUBLIC_TOKENS = {
    "--bg-color": (WEB_CANVAS, "#151316"),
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
