#!/usr/bin/env python3
"""Live probe for the site's AI-agent policy files, edge user-agent rules and scanner traps.

This script is read-only (except the optional rate-limit check, which sends a burst
of unauthenticated POSTs to the logout endpoint). It is not part of the offline CI
gate; run it after a deployment or firewall change from a network that is not
already being challenged by Vercel's automatic bot protection:

    python tools/site-tests/ai_agent_waf_probe.py
    python tools/site-tests/ai_agent_waf_probe.py --check-rate-limit
    python tools/site-tests/ai_agent_waf_probe.py --groups policy,allowed
"""

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
from collections import Counter

DEFAULT_BASE = "https://nexachat.io.vn"

BLOCKED_AGENTS = {
    "GPTBot": "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; GPTBot/1.2; +https://openai.com/gptbot)",
    "ClaudeBot": "Mozilla/5.0 (compatible; ClaudeBot/1.0; +claudebot@anthropic.com)",
    "Claude-Code": "Mozilla/5.0 (compatible; Claude-Code/1.0)",
    "Claude-User": "Mozilla/5.0 (compatible; Claude-User/1.0)",
    "Claude-CLI": "claude-cli/1.0.0 (external, cli)",
    "ChatGPT-User": "Mozilla/5.0 (compatible; ChatGPT-User/1.0; +https://openai.com/bot)",
    "ChatGPT Agent": "Mozilla/5.0 (compatible; ChatGPT Agent/1.0)",
    "Cursor": "Mozilla/5.0 (compatible; Cursor/1.0)",
    "Codex": "Mozilla/5.0 (compatible; Codex/1.0)",
    "Devin": "Mozilla/5.0 (compatible; Devin/1.0)",
    "Manus-User": "Mozilla/5.0 (compatible; Manus-User/1.0)",
    "Crawl4AI": "Mozilla/5.0 (compatible; Crawl4AI/1.0)",
    "FirecrawlAgent": "Mozilla/5.0 (compatible; FirecrawlAgent/1.0)",
    "GeminiCLI": "Mozilla/5.0 (compatible; GeminiCLI/1.0)",
    "DeepSeekBot": "Mozilla/5.0 (compatible; DeepSeekBot/1.0)",
    "QwenBot": "Mozilla/5.0 (compatible; QwenBot/1.0)",
    "KimiBot": "Mozilla/5.0 (compatible; KimiBot/1.0)",
    "Kimi-User": "Mozilla/5.0 (compatible; Kimi-User/1.0)",
    "Kimi-SearchBot": "Mozilla/5.0 (compatible; Kimi-SearchBot/1.0)",
    "DoubaoBot": "Mozilla/5.0 (compatible; DoubaoBot/1.0)",
    "ERNIEBot": "Mozilla/5.0 (compatible; ERNIEBot/1.0)",
    "ChatGLM-Spider": "Mozilla/5.0 (compatible; ChatGLM-Spider/1.0)",
    "MoonshotBot": "Mozilla/5.0 (compatible; MoonshotBot/1.0)",
    "TavilyBot": "Mozilla/5.0 (compatible; TavilyBot/1.0)",
    "ExaBot": "Mozilla/5.0 (compatible; ExaBot/1.0)",
    "ExaSearchBot": "Mozilla/5.0 (compatible; ExaSearchBot/1.0)",
    "GrokBot": "Mozilla/5.0 (compatible; GrokBot/1.0)",
    "Grok Bot": "Mozilla/5.0 (compatible; Grok Bot/1.0)",
    "Gemini-Web": "Mozilla/5.0 (compatible; Gemini-Web/1.0)",
    "Google-Gemini": "Mozilla/5.0 (compatible; Google-Gemini/1.0)",
    "You.com": "Mozilla/5.0 (compatible; You.com/1.0)",
    "Phind": "Mozilla/5.0 (compatible; Phind/1.0)",
    "PhindBot": "Mozilla/5.0 (compatible; PhindBot/1.0)",
}

ALLOWED_AGENTS = {
    "Chrome": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36",
    "Googlebot": "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
    "Bingbot": "Mozilla/5.0 (compatible; bingbot/2.0; +http://www.bing.com/bingbot.htm)",
}

# path -> (content-type prefix, markers that must appear)
POLICY_FILES = {
    "/robots.txt": ("text/plain", ("User-agent: GPTBot", "User-agent: Cursor", "User-agent: Codex", "Disallow: /", "Sitemap:", "__usage_ai-training", "/agent-trap/")),
    "/ai.txt": ("text/plain", ("User-agent: *", "Disallow: /", "not authorized", "ai-policy.md", "security.md")),
    "/llms.txt": ("text/plain", ("not authorized", "not a content index", "robots.txt", "ai.txt", "security.txt", "ai-policy.md", "security.md", "agent-trap")),
    "/.well-known/security.txt": ("text/plain", ("Contact:", "Expires:", "Canonical:", "Policy:", "security.md", "ai-policy.md")),
    "/security.txt": ("text/plain", ("Contact:", "Expires:", "Canonical:", "Policy:", "security.md", "ai-policy.md")),
    "/ai-policy.md": ("text/markdown", ("# Chính sách", "## Tiếng Việt", "## English", "not authorized", "robots.txt", "llms.txt", "security.txt", "__usage_ai-training")),
    "/security.md": ("text/markdown", ("# Tổng quan bảo mật", "## Tiếng Việt", "## English", "Security Advisories", "security.txt", "ai-policy.md")),
}

# Scanner/probe paths expected to be denied with 403 + x-vercel-mitigated: deny.
SCANNER_PATHS = {
    "GET": (
        "/.env", "/.git/config", "/.git/HEAD", "/wp-login.php", "/wp-admin/", "/wp-content/",
        "/wp-includes/", "/xmlrpc.php", "/phpmyadmin/", "/phpMyAdmin/", "/adminer.php", "/pma/",
        "/phpinfo.php", "/server-status", "/actuator/env", "/backup.zip", "/backup/db.sql",
        "/dump.sql", "/db.sql", "/config.json", "/config.yml", "/docker-compose.yml",
        "/vendor/phpunit/phpunit/src/Util/PHP/eval-stdin.php", "/cgi-bin/luci", "/debug",
        "/console/login/LoginForm.jsp", "/shell.php", "/check.py",
        "/agent-trap/", "/bot-trap/", "/crawler-check",
    ),
    "POST": ("/wp-login.php",),
}

# Legitimate paths that must keep working (no WAF deny/challenge).
ALLOWED_PATHS = {
    "/": 200,
    "/download.html": 200,
    "/privacy.html": 200,
    "/terms.html": 200,
    "/admin/": 200,
    "/admin/test.php": 200,
    "/social/": 200,
    "/social/clip/example": 200,
    "/social/clip/test.sql": 200,
    "/join/example-token": 200,
    "/join/test.sql": 200,
    "/robots.txt": 200,
    "/ai.txt": 200,
    "/llms.txt": 200,
    "/security.txt": 200,
    "/.well-known/security.txt": 200,
    "/.well-known/assetlinks.json": 200,
    "/ai-policy.md": 200,
    "/security.md": 200,
    "/sitemap.xml": 200,
    "/structured-data.json": 200,
    "/api/social/v1/config": 200,
    "/api/v1/files/probe-backup.sql": 401,
}

RATE_LIMIT_PATH = "/api/social/v1/session/logout"
RATE_LIMIT_BURST = 70
ALL_GROUPS = ("agents", "browsers", "policy", "scanner", "allowed")


def request(base, path, user_agent, method="GET", body=None, timeout=25):
    headers = {"User-Agent": user_agent}
    data = None
    if method == "POST":
        data = json.dumps(body if body is not None else {}).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(base.rstrip("/") + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, dict(response.headers), response.read(200_000).decode("utf-8", "replace")
    except urllib.error.HTTPError as error:
        return error.code, dict(error.headers), error.read(2_000).decode("utf-8", "replace")


def header(headers, name):
    return next((value for key, value in headers.items() if key.lower() == name), "")


def check_rate_limit(base, burst=RATE_LIMIT_BURST):
    print("== Edge rate limit: POST session logout burst ==")
    # Start just after a fixed-window boundary so the whole burst lands in one
    # 60-second window. Without this, a burst that straddles a minute boundary
    # can split 35/35 and never reach the limit even though the rule is working.
    wait = 60 - (time.time() % 60) + 0.3
    if wait > 61:
        wait = 1.0
    print(f"waiting {wait:.1f}s for the next fixed-window boundary")
    time.sleep(wait)
    statuses = Counter()
    mitigated = Counter()
    limited_with_deny = 0
    for _ in range(burst):
        status, headers, _ = request(base, RATE_LIMIT_PATH, ALLOWED_AGENTS["Chrome"], method="POST", body={})
        statuses[status] += 1
        value = header(headers, "x-vercel-mitigated") or "-"
        mitigated[value] += 1
        if status == 429 and value == "deny":
            limited_with_deny += 1
    print(f"burst={burst} statuses={dict(statuses)} mitigated={dict(mitigated)} 429_with_mitigated_deny={limited_with_deny}")
    if limited_with_deny == 0:
        print("FAIL no 429 with x-vercel-mitigated: deny observed in the burst; rule inactive, off-region, challenged, or window rolled over")
        return [f"rate-limit expected 429/x-vercel-mitigated: deny within {burst} POSTs, got statuses={dict(statuses)} mitigated={dict(mitigated)}"]
    print(f"PASS observed {limited_with_deny} HTTP 429 response(s) with x-vercel-mitigated: deny within {burst} rapid POSTs")
    return []


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default=DEFAULT_BASE)
    parser.add_argument("--check-rate-limit", action="store_true", help="send a 70-request POST burst to verify the edge 429 backstop")
    parser.add_argument("--delay", type=float, default=2.0, help="seconds to wait between requests so the probe does not trip Vercel's autonomous bot challenge (default 2.0)")
    parser.add_argument("--groups", default=",".join(ALL_GROUPS), help="comma-separated groups to run: " + ",".join(ALL_GROUPS))
    args = parser.parse_args()
    selected = {group.strip().lower() for group in args.groups.split(",") if group.strip()}
    unknown = selected - set(ALL_GROUPS)
    if unknown:
        parser.error(f"unknown group(s): {sorted(unknown)}; choose from {ALL_GROUPS}")
    failures = []
    chrome = ALLOWED_AGENTS["Chrome"]

    def pause():
        if args.delay > 0:
            time.sleep(args.delay)

    if "agents" in selected:
        print("== AI user agents denied at the edge ==")
        for name, user_agent in BLOCKED_AGENTS.items():
            status, headers, _ = request(args.base_url, "/", user_agent)
            mitigated = header(headers, "x-vercel-mitigated")
            ok = status == 403 and mitigated == "deny"
            print(("PASS" if ok else "FAIL") + f" {name:16} status={status} mitigated={mitigated or '-'}")
            if not ok:
                failures.append(f"{name} expected 403/deny, got {status}/{mitigated or '-'}")
            pause()

    if "browsers" in selected:
        print("== Browsers and search engines still allowed ==")
        for name, user_agent in ALLOWED_AGENTS.items():
            status, headers, _ = request(args.base_url, "/", user_agent)
            mitigated = header(headers, "x-vercel-mitigated")
            ok = status == 200 and mitigated != "deny"
            print(("PASS" if ok else "FAIL") + f" {name:16} status={status} mitigated={mitigated or '-'}")
            if not ok:
                failures.append(f"{name} expected 200, got {status}/{mitigated or '-'}")
            pause()

    if "policy" in selected:
        print("== Policy text and Markdown files served ==")
        for path, (expected_type, markers) in POLICY_FILES.items():
            status, headers, body = request(args.base_url, path, chrome)
            content_type = header(headers, "content-type")
            missing = [marker for marker in markers if marker not in body]
            ok = status == 200 and expected_type in content_type.lower() and not missing
            print(("PASS" if ok else "FAIL") + f" {path:28} status={status} content-type={content_type or '-'}"
                  + (f" missing={missing}" if missing else ""))
            if not ok:
                failures.append(f"{path} expected 200/{expected_type} with markers {markers}, got {status}/{content_type}; missing={missing}")
            pause()

    if "scanner" in selected:
        print("== Scanner, secret-file and trap paths blocked (403 deny or autonomous challenge) ==")
        denied = 0
        challenged = 0
        for method, paths in SCANNER_PATHS.items():
            for path in paths:
                status, headers, _ = request(args.base_url, path, chrome, method=method)
                mitigated = header(headers, "x-vercel-mitigated")
                ok = status == 403 and mitigated in ("deny", "challenge")
                if mitigated == "deny":
                    denied += 1
                elif mitigated == "challenge":
                    challenged += 1
                print(("PASS" if ok else "FAIL") + f" {method:4} {path:56} status={status} mitigated={mitigated or '-'}")
                if not ok:
                    failures.append(f"{method} {path} expected 403 deny or challenge, got {status}/{mitigated or '-'}")
                pause()
        print(f"scanner matrix: deny={denied} challenge={challenged} total={denied + challenged}")
        if denied == 0 and challenged > 0:
            failures.append("scanner paths were all challenged without any explicit deny; this IP is already being challenged, rerun from a fresh IP to verify the custom scanner rule")
        elif challenged > 0:
            print("note: after roughly 9-10 scanner-like probes Vercel's autonomous challenge can take over from the explicit deny; both block with 403. Rerun a small batch later/from a fresh IP to see explicit deny on more paths.")

    if "allowed" in selected:
        print("== Legitimate pages, invite/social/admin flows and API rewrites still work ==")
        for path, expected in ALLOWED_PATHS.items():
            status, headers, _ = request(args.base_url, path, chrome)
            mitigated = header(headers, "x-vercel-mitigated")
            ok = status == expected and mitigated != "deny"
            print(("PASS" if ok else "FAIL") + f" {path:40} expected={expected} status={status} mitigated={mitigated or '-'}")
            if not ok:
                failures.append(f"{path} expected {expected} without deny, got {status}/{mitigated or '-'}")
            pause()

    if args.check_rate_limit:
        failures.extend(check_rate_limit(args.base_url))

    if failures:
        print(f"\n{len(failures)} failure(s):")
        for failure in failures:
            print(" - " + failure)
        return 1
    print("\nALL AI-AGENT POLICY AND DEFLECTION PROBES PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
