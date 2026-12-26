"""Static guardrails for the example Prometheus alert rules."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

try:  # PyYAML is optional on developer machines; the CI runner may not ship it.
    import yaml
except ImportError:  # pragma: no cover - exercised when PyYAML is absent
    yaml = None

REPO_ROOT = Path(__file__).resolve().parents[2]
RULES_PATH = REPO_ROOT / "tools" / "observability" / "prometheus-alerts.yml"

REQUIRED_ALERTS = {
    # nexachat-errors
    "NexaChatHighErrorRate",
    # nexachat-performance
    "NexaChatDeltaSyncSlow",
    # nexachat-dependencies
    "NexaChatPushFailures",
    "NexaChatLlmFallbackHigh",
    "NexaChatDatabaseSlow",
    # nexachat-storage
    "NexaChatStorageFailureRate",
    "NexaChatStorageOperationSlow",
    "NexaChatStorageStreamSlow",
    # nexachat-realtime
    "NexaChatWsSessionCapacityHigh",
    "NexaChatWsSessionsRejected",
    # nexachat-runtime (Spring Boot Actuator meters)
    "NexaChatHeapPressure",
    "NexaChatMetaspacePressure",
    "NexaChatGcPauseHigh",
    "NexaChatHikariPoolSaturation",
    "NexaChatHikariPendingConnections",
    "NexaChatHikariConnectionTimeouts",
    "NexaChatDiskSpaceFractionLow",
    "NexaChatDiskSpaceLow",
    # nexachat-http (Spring Boot Actuator meters)
    "NexaChatReadinessDown",
    "NexaChatHttpLatencyHigh",
}

# Prometheus (Micrometer snake_case) series names an alert expression may use.
KNOWN_METRICS = {
    # Server instrumentation (ObservabilityMetrics / StompSessionRegistry)
    "nexachat_delta_sync_duration_seconds_bucket",
    "nexachat_push_sends_total",
    "nexachat_llm_duration_seconds_count",
    "nexachat_repository_calls_seconds_sum",
    "nexachat_repository_calls_seconds_count",
    "nexachat_storage_operations_total",
    "nexachat_storage_operation_duration_seconds_bucket",
    "nexachat_storage_stream_duration_seconds_bucket",
    "nexachat_ws_sessions_active",
    "nexachat_ws_sessions_max",
    "nexachat_ws_sessions_rejected_total",
    # Spring Boot Actuator / Micrometer
    "http_server_requests_seconds_count",
    "http_server_requests_seconds_sum",
    "jvm_memory_used_bytes",
    "jvm_memory_max_bytes",
    "jvm_gc_pause_seconds_sum",
    "jvm_gc_pause_seconds_count",
    "hikaricp_connections_active",
    "hikaricp_connections_max",
    "hikaricp_connections_pending",
    "hikaricp_connections_timeout_total",
    "disk_free_bytes",
    "disk_total_bytes",
}

PROMQL_KEYWORDS = {
    "sum",
    "min",
    "max",
    "avg",
    "rate",
    "increase",
    "clamp_min",
    "histogram_quantile",
    "by",
    "without",
    "on",
    "ignoring",
    "group_left",
    "group_right",
    "bool",
    "and",
    "or",
    "unless",
    "offset",
    "inf",
    "nan",
}

ALERT_HEADER = re.compile(r"^(\s*)- alert:\s*([A-Za-z0-9_]+)\s*$")


def alert_blocks(text: str) -> list[tuple[str, list[str]]]:
    lines = text.splitlines()
    blocks: list[tuple[str, list[str]]] = []
    index = 0
    while index < len(lines):
        match = ALERT_HEADER.match(lines[index])
        if not match:
            index += 1
            continue
        indent = len(match.group(1))
        name = match.group(2)
        body: list[str] = []
        cursor = index + 1
        while cursor < len(lines):
            following = lines[cursor]
            stripped = following.strip()
            if stripped and not stripped.startswith("#"):
                following_indent = len(following) - len(following.lstrip())
                if following_indent <= indent and (
                    stripped.startswith("- ") or following_indent < indent
                ):
                    break
            body.append(following)
            cursor += 1
        blocks.append((name, body))
        index = cursor
    return blocks


def field_value(body: list[str], key: str) -> str | None:
    pattern = re.compile(rf"^\s+{re.escape(key)}:\s*(.*)$")
    for index, line in enumerate(body):
        match = pattern.match(line)
        if not match:
            continue
        value = match.group(1).strip()
        if value not in {"|", ">", "|-", ">-"}:
            return value
        base_indent = len(line) - len(line.lstrip())
        parts: list[str] = []
        for following in body[index + 1 :]:
            if not following.strip():
                continue
            following_indent = len(following) - len(following.lstrip())
            if following_indent <= base_indent:
                break
            parts.append(following.strip())
        return "\n".join(parts)
    return None


def metric_names(expression: str) -> set[str]:
    cleaned = re.sub(r"\{[^}]*\}", " ", expression)
    cleaned = re.sub(r"\[[^\]]*\]", " ", cleaned)
    cleaned = re.sub(r"\b(?:by|without)\s*\([^)]*\)", " ", cleaned)
    cleaned = re.sub(r'"[^"]*"', " ", cleaned)
    tokens = re.findall(r"[A-Za-z_:][A-Za-z0-9_:]*", cleaned)
    return {
        token
        for token in tokens
        if token not in PROMQL_KEYWORDS and token not in {"le"}
    }


class ObservabilityRulesTest(unittest.TestCase):
    def setUp(self) -> None:
        self.text = RULES_PATH.read_text(encoding="utf-8")
        self.blocks = alert_blocks(self.text)

    def test_expected_alerts_present_and_unique(self) -> None:
        names = [name for name, _ in self.blocks]
        self.assertEqual(len(names), len(set(names)), f"duplicate alert names: {names}")
        self.assertEqual(
            sorted(REQUIRED_ALERTS - set(names)),
            [],
            "missing required alert rules",
        )

    def test_every_alert_is_complete(self) -> None:
        self.assertTrue(self.blocks, "no alert rules found")
        for name, body in self.blocks:
            with self.subTest(alert=name):
                expression = field_value(body, "expr")
                self.assertTrue(expression and expression.strip(), "missing expr")
                for opening, closing in (("(", ")"), ("{", "}"), ("[", "]")):
                    self.assertEqual(
                        expression.count(opening),
                        expression.count(closing),
                        f"unbalanced {opening}{closing} in expression",
                    )
                duration = field_value(body, "for")
                self.assertRegex(duration or "", r"^\d+[smhd]$")
                severity = field_value(body, "severity")
                self.assertIn(severity, {"warning", "critical"})
                self.assertTrue((field_value(body, "summary") or "").strip())
                self.assertTrue((field_value(body, "description") or "").strip())

    def test_only_known_metric_names_are_referenced(self) -> None:
        for name, body in self.blocks:
            with self.subTest(alert=name):
                expression = field_value(body, "expr") or ""
                referenced = metric_names(expression)
                self.assertTrue(referenced, "expression references no known metric")
                unknown = sorted(referenced - KNOWN_METRICS)
                self.assertEqual(unknown, [], f"unknown metric names in {name}: {unknown}")

    @unittest.skipUnless(yaml is not None, "PyYAML not installed")
    def test_yaml_document_structure(self) -> None:
        document = yaml.safe_load(self.text)
        self.assertIsInstance(document, dict)
        groups = document.get("groups")
        self.assertIsInstance(groups, list)
        parsed_rules = [rule for group in groups for rule in group["rules"]]
        self.assertEqual(len(parsed_rules), len(self.blocks))
        for rule in parsed_rules:
            with self.subTest(alert=rule["alert"]):
                self.assertIn("expr", rule)
                self.assertIn("for", rule)
                self.assertIn(rule["labels"]["severity"], {"warning", "critical"})
                self.assertIn("summary", rule["annotations"])
                self.assertIn("description", rule["annotations"])


if __name__ == "__main__":
    unittest.main()
