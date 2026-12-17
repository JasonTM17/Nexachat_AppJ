import { readFileSync } from 'node:fs';

// Use the same blocking stylesheet order as the Social shell, including feature modules.
export function socialStyles() {
  const root = new URL('../../site/social/', import.meta.url);
  const html = readFileSync(new URL('index.html', root), 'utf8');
  return [...html.matchAll(/<link rel="stylesheet" href="\/social\/([\w/-]+\.css)">/g)]
    .map(([, path]) => readFileSync(new URL(path, root), 'utf8'))
    .join('\n');
}
