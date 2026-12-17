import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const SITE = new URL('../../site/', import.meta.url);
const read = (path) => readFileSync(new URL(path, SITE), 'utf8');

const AGENTS = [
  'GPTBot',
  'ClaudeBot',
  'Claude-Code',
  'ChatGPT Agent',
  'Cursor',
  'Codex',
  'Devin',
  'Manus-User',
  'Crawl4AI',
  'GeminiCLI',
  'Gemini-Web',
  'Google-Gemini',
  'PerplexityBot',
  'FirecrawlAgent',
  'DeepSeekBot',
  'QwenBot',
  'Kimi-User',
  'DoubaoBot',
  'ERNIEBot',
  'ChatGLM-Spider',
  'MoonshotBot',
  'TavilyBot',
  'ExaBot',
  'GrokBot',
  'You.com',
  'Phind',
];
const TXT_PATHS = ['/robots.txt', '/ai.txt', '/llms.txt', '/security.txt', '/.well-known/security.txt'];
const MARKDOWN_PATHS = ['/ai-policy.md', '/security.md'];
const TRAP_PATHS = ['/agent-trap/', '/bot-trap/', '/crawler-check'];

test('robots.txt opts out the AI crawler and coding-agent group', () => {
  const robots = read('robots.txt');
  const aiGroup = robots.split('User-agent: *', 1)[0];
  for (const agent of AGENTS) {
    assert.ok(aiGroup.includes(`User-agent: ${agent}`), `robots.txt missing ${agent}`);
  }
  assert.ok(aiGroup.includes('Disallow: /'), 'AI group must disallow all paths');
  assert.match(robots, /User-agent: __usage_ai-training\r?\nDisallow: \//, 'shared training preference token');
  assert.match(robots, /User-agent: \*\nAllow: \/\n/);
  assert.ok(robots.includes('Sitemap: https://nexachat.io.vn/sitemap.xml'));
});

test('robots.txt lists the deflection traps only as disallowed for regular crawlers', () => {
  const robots = read('robots.txt');
  const wildcard = robots.split('User-agent: *', 2)[1] ?? '';
  for (const trap of TRAP_PATHS) {
    assert.ok(wildcard.includes(`Disallow: ${trap}`), `wildcard group must disallow ${trap}`);
  }
  assert.ok(!/^Allow:\s*\/agent-trap/m.test(robots), 'traps must never be allowed');
});

test('ai.txt opts out all automated agents', () => {
  const ai = read('ai.txt').toLowerCase();
  assert.ok(ai.includes('not authorized'));
  assert.ok(ai.includes('user-agent: *'));
  assert.ok(ai.includes('disallow: /'));
  for (const reference of ['robots.txt', 'llms.txt', 'security.txt', 'ai-policy.md', 'security.md']) {
    assert.ok(ai.includes(reference), `ai.txt must reference ${reference}`);
  }
});

test('llms.txt states the agent opt-out instead of inviting LLM use', () => {
  const llms = read('llms.txt').toLowerCase();
  assert.ok(llms.includes('not authorized'));
  assert.ok(llms.includes('not a content index'));
  assert.ok(llms.includes('disallow: /'));
  for (const reference of ['robots.txt', 'ai.txt', 'security.txt', 'security.md', 'ai-policy.md', '__usage_ai-training', 'agent-trap']) {
    assert.ok(llms.includes(reference), `llms.txt must reference ${reference}`);
  }
});

test('security.txt follows RFC 9116 and has a valid future expiry', () => {
  const security = read('.well-known/security.txt');
  assert.equal(read('security.txt').trim(), security.trim(), 'top-level copy must match');
  const fields = Object.fromEntries(
    [...security.matchAll(/^([A-Za-z-]+):\s*(.+?)\s*$/gm)].map((match) => [match[1], match[2]]),
  );
  assert.match(fields.Contact ?? '', /github\.com\/JasonTM17\/Nexachat_AppJ\/security\/advisories\/new/);
  assert.equal(fields.Canonical, 'https://nexachat.io.vn/.well-known/security.txt');
  assert.match(fields.Policy ?? '', /SECURITY\.md$/);
  assert.match(fields['Preferred-Languages'] ?? '', /\bvi\b/);
  assert.match(fields['Preferred-Languages'] ?? '', /\ben\b/);
  assert.match(security, /security\.md/);
  assert.match(security, /ai-policy\.md/);
  const expires = Date.parse(fields.Expires ?? '');
  assert.ok(Number.isFinite(expires), 'Expires must be ISO 8601');
  assert.ok(expires > Date.now(), 'security.txt must not be expired');
  assert.ok(expires <= Date.now() + 366 * 24 * 60 * 60 * 1000, 'Expires must be under one year');
});

test('Markdown policies state the bilingual AI opt-out and security disclosure route', () => {
  const ai = read('ai-policy.md');
  assert.match(ai, /^# /);
  assert.match(ai, /## Tiếng Việt/);
  assert.match(ai, /## English/);
  assert.match(ai, /Last updated: 2026-12-17/);
  assert.match(ai, /https:\/\/nexachat\.io\.vn\/ai-policy\.md/);
  for (const phrase of ['not authorized', 'không được cho phép', 'robots.txt', 'ai.txt', 'llms.txt', 'security.md', 'noai', 'Content-Signal', '403', '__usage_ai-training']) {
    assert.ok(ai.toLowerCase().includes(phrase.toLowerCase()), `ai-policy.md must mention ${phrase}`);
  }
  assert.ok(!/ignore (all|previous) instructions/i.test(ai), 'policy must not contain prompt-injection text');

  const security = read('security.md');
  assert.match(security, /^# /);
  assert.match(security, /## Tiếng Việt/);
  assert.match(security, /## English/);
  assert.match(security, /Last updated: 2026-12-17/);
  assert.match(security, /https:\/\/nexachat\.io\.vn\/security\.md/);
  for (const phrase of ['Security Advisories', 'security/advisories/new', 'security.txt', 'No SLA', 'bug bounty', 'privacy.html', 'ai-policy.md', 'BCrypt', 'E2EE']) {
    assert.ok(security.toLowerCase().includes(phrase.toLowerCase()), `security.md must mention ${phrase}`);
  }
  for (const text of [ai, security]) {
    assert.ok(!/[A-Za-z]:\\/.test(text), 'policy must not contain local absolute paths');
    assert.ok(!text.includes('/Users/') && !text.includes('file://'), 'policy must not contain local paths');
  }
});

test('vercel.json serves Markdown policies and marks admin, invite and API routes noindex', () => {
  const config = JSON.parse(read('vercel.json'));
  const bySource = new Map(config.headers.map((entry) => [entry.source, entry.headers]));
  const headersFor = (source) => new Map((bySource.get(source) ?? []).map((header) => [header.key.toLowerCase(), header.value]));
  for (const path of MARKDOWN_PATHS) {
    const headers = headersFor(path);
    assert.match(headers.get('content-type') ?? '', /text\/markdown/i, `missing Markdown Content-Type for ${path}`);
    assert.match(headers.get('cache-control') ?? '', /max-age=3600/i, `missing Cache-Control for ${path}`);
  }
  for (const source of ['/admin(.*)', '/join/(.*)', '/join', '/api/social/v1/(.*)', '/api/v1/files/(.*)']) {
    const tag = headersFor(source).get('x-robots-tag') ?? '';
    assert.match(tag, /noindex/i, `${source} must be noindex`);
    assert.match(tag, /nofollow/i, `${source} must be nofollow`);
  }
});

test('deployment excludes internal tooling and repository docs from the public site', () => {
  const patterns = read('.vercelignore')
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line && !line.startsWith('#'));
  for (const required of ['check.py', '*.py', 'README.md', '.vercelignore', '.gitignore', '__pycache__/', '*.pyc']) {
    assert.ok(patterns.includes(required), `.vercelignore must exclude ${required}`);
  }
  assert.ok(read('check.py').includes('SITE_DIR'), 'check.py still exists in site/ for CI');
});
test('vercel.json explicitly serves all policy text files as text/plain', () => {
  const config = JSON.parse(read('vercel.json'));
  const bySource = new Map(config.headers.map((entry) => [entry.source, entry.headers]));
  for (const path of TXT_PATHS) {
    const headers = new Map((bySource.get(path) ?? []).map((header) => [header.key.toLowerCase(), header.value]));
    assert.match(headers.get('content-type') ?? '', /text\/plain/i, `missing Content-Type for ${path}`);
    assert.match(headers.get('cache-control') ?? '', /max-age=3600/i, `missing Cache-Control for ${path}`);
  }
});
