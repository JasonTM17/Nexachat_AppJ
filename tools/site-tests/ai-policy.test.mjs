import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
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

function parseRobotsGroups(body) {
  const groups = [];
  let agents = [];
  let rules = [];
  for (const raw of body.split(/\r?\n/)) {
    if (!raw.trim()) {
      if (agents.length || rules.length) {
        groups.push({ agents, rules });
        agents = [];
        rules = [];
      }
      continue;
    }
    const line = raw.split('#', 1)[0].trim();
    if (!line) continue;
    const colon = line.indexOf(':');
    if (colon < 0) continue;
    const key = line.slice(0, colon).trim().toLowerCase();
    const value = line.slice(colon + 1).trim();
    if (key === 'user-agent') {
      if (rules.length) {
        groups.push({ agents, rules });
        agents = [];
        rules = [];
      }
      agents.push(value);
    } else if (key === 'allow' || key === 'disallow') {
      rules.push([key, value]);
    }
  }
  if (agents.length || rules.length) groups.push({ agents, rules });
  return groups;
}

test('robots.txt opts out the AI crawler and coding-agent group', () => {
  const robots = read('robots.txt');
  const groups = parseRobotsGroups(robots);
  for (const agent of AGENTS) {
    assert.ok(
      groups.some((group) => group.agents.includes(agent) && group.rules.some(([key, value]) => key === 'disallow' && value === '/')),
      `robots.txt missing ${agent} with Disallow: /`,
    );
  }
  assert.ok(
    groups.some((group) => group.agents.includes('__usage_ai-training') && !group.agents.includes('*')
      && group.rules.some(([key, value]) => key === 'disallow' && value === '/')),
    'shared training preference token must have its own Disallow: / group',
  );
  const wildcard = groups.find((group) => group.agents.includes('*'));
  assert.ok(wildcard, 'robots.txt must keep a wildcard group');
  assert.ok(wildcard.rules.some(([key, value]) => key === 'allow' && value === '/'), 'wildcard must allow /');
  assert.ok(robots.includes('Sitemap: https://nexachat.io.vn/sitemap.xml'));
});

test('robots.txt lists the deflection traps only as disallowed for regular crawlers', () => {
  const groups = parseRobotsGroups(read('robots.txt'));
  const wildcard = groups.find((group) => group.agents.includes('*'));
  assert.ok(wildcard, 'robots.txt must keep a wildcard group');
  for (const trap of TRAP_PATHS) {
    assert.ok(wildcard.rules.some(([key, value]) => key === 'disallow' && value === trap), `wildcard group must disallow ${trap}`);
  }
  assert.ok(
    groups.every((group) => group.rules.every(([key, value]) => key !== 'allow' || !TRAP_PATHS.some((trap) => value.startsWith(trap)))),
    'traps must never be allowed',
  );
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

test('static publish inputs are limited to reviewed assets and excluded tooling', () => {
  const files = readdirSync(SITE, { recursive: true, withFileTypes: true });
  const rules = read('.vercelignore').split(/\r?\n/).map((line) => line.trim());
  assert.ok(!rules.some((line) => line.startsWith('!')), 'review any re-inclusions before publishing');
  for (const entry of files) {
    if (entry.isDirectory()) continue;
    assert.ok(entry.isFile(), 'site cannot include links');
    const file = entry.name;
    if (['.gitignore', '.vercelignore', 'README.md', 'check.py'].includes(file)) {
      assert.ok(rules.includes(file));
      continue;
    }
    if (['security.md', 'ai-policy.md'].includes(file)) continue;
    assert.match(file, /^[^.].*\.(?:css|html|js|json|png|svg|txt|webmanifest|webp|woff2|xml)$/);
  }
});

test('direct API declared agent policy matches site product names and keeps QA browsers available', () => {
  const products = readFileSync(new URL('../../server/src/main/resources/denied-agent-products.txt', import.meta.url), 'utf8')
    .trim().split(/\r?\n/);
  const declared = [...read('robots.txt').matchAll(/^User-agent: (.+)$/gm)].map((match) => match[1])
    .filter((name) => !['*', '__usage_ai-training'].includes(name));
  assert.deepEqual(products, declared);
  assert.ok(!products.some((name) => /chrome|okhttp/i.test(name)));
});
