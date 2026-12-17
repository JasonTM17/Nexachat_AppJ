#!/usr/bin/env python3
"""Live probe for the site's AI-agent policy text files and edge user-agent rules.

This script is read-only: it sends GET requests with normal and AI-agent user agents,
then verifies the policy files are served as text/plain. It is not part of the offline
CI gate; run it after a deployment when the Vercel Firewall configuration may have
changed.
"""

import argparse
import sys
import urllib.error
import urllib.request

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

POLICY_FILES = {
    "/robots.txt": ("User-agent: GPTBot", "User-agent: Cursor", "User-agent: Codex", "Disallow: /", "Sitemap:"),
    "/ai.txt": ("User-agent: *", "Disallow: /", "not authorized"),
    "/llms.txt": ("not authorized", "robots.txt", "ai.txt", "security.txt"),
    "/.well-known/security.txt": ("Contact:", "Expires:", "Canonical:", "Policy:"),
    "/security.txt": ("Contact:", "Expires:", "Canonical:", "Policy:"),
}


def get(base, path, user_agent, timeout=25):
    request = urllib.request.Request(base.rstrip("/") + path, headers={"User-Agent": user_agent})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, dict(response.headers), response.read(200_000).decode("utf-8", "replace")
    except urllib.error.HTTPError as error:
        return error.code, dict(error.headers), error.read(2_000).decode("utf-8", "replace")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default=DEFAULT_BASE)
    args = parser.parse_args()
    failures = []

    print("== AI user agents denied at the edge ==")
    for name, user_agent in BLOCKED_AGENTS.items():
        status, headers, _ = get(args.base_url, "/", user_agent)
        mitigated = next((value for key, value in headers.items() if key.lower() == "x-vercel-mitigated"), "")
        ok = status == 403 and mitigated == "deny"
        print(("PASS" if ok else "FAIL") + f" {name:16} status={status} mitigated={mitigated or '-'}")
        if not ok:
            failures.append(f"{name} expected 403/deny, got {status}/{mitigated or '-'}")

    print("== Browsers and search engines still allowed ==")
    for name, user_agent in ALLOWED_AGENTS.items():
        status, headers, _ = get(args.base_url, "/", user_agent)
        ok = status == 200
        print(("PASS" if ok else "FAIL") + f" {name:16} status={status}")
        if not ok:
            failures.append(f"{name} expected 200, got {status}")

    print("== Policy text files served ==")
    for path, markers in POLICY_FILES.items():
        status, headers, body = get(args.base_url, path, ALLOWED_AGENTS["Chrome"])
        content_type = next((value for key, value in headers.items() if key.lower() == "content-type"), "")
        missing = [marker for marker in markers if marker not in body]
        ok = status == 200 and "text/plain" in content_type.lower() and not missing
        print(("PASS" if ok else "FAIL") + f" {path:28} status={status} content-type={content_type or '-'}"
              + (f" missing={missing}" if missing else ""))
        if not ok:
            failures.append(f"{path} expected 200/text/plain with markers {markers}, got {status}/{content_type}; missing={missing}")

    if failures:
        print(f"\n{len(failures)} failure(s):")
        for failure in failures:
            print(" - " + failure)
        return 1
    print("\nALL AI-AGENT POLICY PROBES PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
