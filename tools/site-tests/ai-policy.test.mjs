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

test('robots.txt opts out the AI crawler and coding-agent group', () => {
  const robots = read('robots.txt');
  const aiGroup = robots.split('User-agent: *', 1)[0];
  for (const agent of AGENTS) {
    assert.ok(aiGroup.includes(`User-agent: ${agent}`), `robots.txt missing ${agent}`);
  }
  assert.ok(aiGroup.includes('Disallow: /'), 'AI group must disallow all paths');
  assert.match(robots, /User-agent: \*\nAllow: \/\n/);
  assert.ok(robots.includes('Sitemap: https://nexachat.io.vn/sitemap.xml'));
});

test('ai.txt opts out all automated agents', () => {
  const ai = read('ai.txt').toLowerCase();
  assert.ok(ai.includes('not authorized'));
  assert.ok(ai.includes('user-agent: *'));
  assert.ok(ai.includes('disallow: /'));
  assert.ok(ai.includes('robots.txt'));
  assert.ok(ai.includes('llms.txt'));
  assert.ok(ai.includes('security.txt'));
});

test('llms.txt states the agent opt-out instead of inviting LLM use', () => {
  const llms = read('llms.txt').toLowerCase();
  assert.ok(llms.includes('not authorized'));
  assert.ok(llms.includes('disallow: /'));
  for (const reference of ['robots.txt', 'ai.txt', 'security.txt', 'security.md']) {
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
  const expires = Date.parse(fields.Expires ?? '');
  assert.ok(Number.isFinite(expires), 'Expires must be ISO 8601');
  assert.ok(expires > Date.now(), 'security.txt must not be expired');
  assert.ok(expires <= Date.now() + 366 * 24 * 60 * 60 * 1000, 'Expires must be under one year');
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
