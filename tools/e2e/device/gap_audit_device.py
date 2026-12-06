"""API36 hosted-emulator adapter; preserve original journey assertions."""
from contextlib import contextmanager
from unittest.mock import patch
import re
import stable_journeys as sj

_original_snapshot = sj.snapshot_settings
_original_cell = sj._a11y_sweep_cell


class DiagnosticAdb(sj.Adb):
    def command(self, *args, **kwargs):
        try:
            return super().command(*args, **kwargs)
        except sj.EnvironmentFailure as exc:
            # Never include input text, tokens, passwords or arbitrary argv.
            safe = " ".join(args[:3]) if args[:2] in (
                ("shell", "cmd"), ("shell", "settings"), ("shell", "getprop")
            ) else str(args[0])
            raise sj.EnvironmentFailure(f"{safe}: {exc}") from exc


def night_value(value):
    m = re.fullmatch(r"(?:Night mode: )?(auto|yes|no|custom_bedtime|custom_schedule)", value.strip())
    if not m:
        raise sj.HarnessError("unrecognized night mode; refusing to guess")
    return m[1]


def app_locales(adb):
    raw = adb.command("shell", "cmd", "locale", "get-app-locales", sj.PACKAGE, "--user", "0")
    match = re.fullmatch(r"Locales for " + re.escape(sj.PACKAGE) + r" for user 0 are \[([A-Za-z0-9,-]*)\]", raw)
    if not match:
        raise sj.EnvironmentFailure("app locale readback unavailable")
    return match[1]


def set_app_locales(adb, locales):
    args = ["shell", "cmd", "locale", "set-app-locales", sj.PACKAGE, "--user", "0"]
    if locales:
        if not re.fullmatch(r"[A-Za-z0-9,-]+", locales):
            raise sj.HarnessError("invalid locale list")
        args.extend(["--locales", locales])
    adb.command(*args)
    if app_locales(adb) != locales:
        raise sj.EnvironmentFailure("app locale readback mismatch")


def snapshot(adb, helper):
    values = _original_snapshot(adb, helper)
    if adb.command("shell", "pm", "path", sj.PACKAGE, check=False).startswith("package:"):
        values["app_locales"] = app_locales(adb)
    return values


def restore(adb, helper, before):
    failures = []
    try:
        helper.restore_device_settings(before)
        if before.get("system_locales") == "null" and adb.command(
                "shell", "settings", "get", "system", "system_locales") != "null":
            adb.command("shell", "settings", "delete", "system", "system_locales")
    except Exception as exc:
        failures.append("settings restore: " + type(exc).__name__)
    try:
        desired = night_value(before["night_mode"])
        if night_value(adb.command("shell", "cmd", "uimode", "night")) != desired:
            adb.command("shell", "cmd", "uimode", "night", desired)
    except Exception as exc:
        failures.append("night mode restore: " + type(exc).__name__)
    try:
        if "app_locales" in before and app_locales(adb) != before["app_locales"]:
            set_app_locales(adb, before["app_locales"])
    except Exception as exc:
        failures.append("app locale restore: " + type(exc).__name__)
    after = snapshot(adb, helper)
    for key, value in before.items():
        if key == "night_mode":
            match = night_value(after[key]) == night_value(value)
        else:
            match = after.get(key) == value
        if not match:
            failures.append("restore readback mismatch: " + key)
    if failures:
        raise sj.HarnessError("; ".join(failures))
    return after


def apply_variant(adb, variant):
    if (variant["font_scale"] not in {"1.0", "2.0"} or variant["night"] not in {"yes", "no"}
            or variant["locale"] not in {"en-US", "vi-VN"}):
        raise sj.HarnessError("invalid accessibility variant")
    adb.command("shell", "settings", "put", "system", "font_scale", variant["font_scale"])
    adb.command("shell", "cmd", "uimode", "night", variant["night"])
    # Use the per-app locale command on stock API36; no device-wide locale mutation.
    set_app_locales(adb, variant["locale"])
    if float(adb.command("shell", "settings", "get", "system", "font_scale")) != float(variant["font_scale"]):
        raise sj.EnvironmentFailure("font scale readback mismatch")
    if night_value(adb.command("shell", "cmd", "uimode", "night")) != variant["night"]:
        raise sj.EnvironmentFailure("night mode readback mismatch")


def verified_cell(context, oracle, density, variant, screen, group_title):
    cell = _original_cell(context, oracle, density, variant, screen, group_title)
    actual = app_locales(context["adb"])
    if actual != variant["locale"]:
        raise sj.EnvironmentFailure("app locale changed during sweep")
    cell["app_locale_readback"] = actual
    cell["locale_scope"] = "per-app; system language unchanged"
    # The existing bilingual labels dialog gives visible language evidence as
    # well as platform setting readback. Do not count English UI as Vietnamese.
    if screen["screen"] == "labels":
        expected = "Hoàn tất" if variant["locale"] == "vi-VN" else "Done"
        if not any(node.text.strip() == expected for node in sj._ui_nodes(context)):
            raise sj.EnvironmentFailure("localized labels dialog did not reflect requested app locale")
        cell["localized_label_verified"] = expected
    return cell


@contextmanager
def device_overrides():
    with patch.object(sj, "snapshot_settings", snapshot), \
         patch.object(sj, "restore_settings", restore), \
         patch.object(sj, "_night_mode_value", night_value), \
         patch.object(sj, "set_accessibility_variant", apply_variant), \
         patch.object(sj, "_a11y_sweep_cell", verified_cell):
        yield
