"""Build offline guidance for all surfaces. Run with --check in CI."""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = Path(__file__).resolve().parent
GUIDANCE = json.loads((BASE / 'guidance.json').read_text(encoding='utf8'))


def quote(value):
    return json.dumps(value, ensure_ascii=False)


def outputs():
    banner = "// Source: tools/safety/guidance.json. Update via tools/safety/sync_guidance.py.\n"
    yield "site/social/chat/domain/guidance.js", banner + "export const guidance = " + json.dumps(
        GUIDANCE, ensure_ascii=False, indent=2) + ";\n"
    rules = []
    for entry in GUIDANCE:
        def phrases(key):
            return 'new String[]{' + ', '.join(map(quote, entry[key])) + '}'
        rules.append('        new Guide(' + ', '.join([quote(entry['id']), quote(entry['category']),
            phrases('topic'), phrases('evidence'), quote(entry['examples']), quote(entry['vi']), quote(entry['en'])]) + ')')
    java = (BASE / 'SafetyGuidance.java.in').read_text(encoding='utf8').replace('/* GUIDES */', ',\n'.join(rules))
    for prefix, package in [('server', 'rag.safety.support'), ('android/app', 'feature.safety.model')]:
        path = prefix + '/src/main/java/com/nexachat/' + package.replace('.', '/') + '/SafetyGuidance.java'
        yield path, banner + java.replace('PACKAGE', package)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    for name, content in outputs():
        target = ROOT / name
        if args.check:
            if target.read_text(encoding='utf8') != content:
                raise SystemExit('Stale guidance in ' + name)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding='utf8', newline='\n')
