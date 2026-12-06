#!/usr/bin/env bash
# Backend-only adaptation of the previously run fixture013_stack.sh (0f9d78a).
set -Eeuo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || { echo BLOCKED_NOT_OWNED_RUNNER; exit 2; }
mode=${1:?start or cleanup}
lane=${CONTRACT_LANE:?}
case "$lane" in auth|idempotency|ai|admin) ;; *) exit 2 ;; esac
root=${RUNNER_TEMP:?}/nexa-contract-private
out=$RUNNER_TEMP/nexa-contract
project=nexa_contract_${GITHUB_RUN_ID:?}_${GITHUB_RUN_ATTEMPT:?}_$lane
mkdir -p "$out"
if [[ "$mode" == cleanup ]]; then
  if [[ -f "$root/fixture.env" && -f "$root/compose.yml" ]]; then
    timeout --kill-after=5s 80s env -i "PATH=$PATH" "HOME=$HOME" docker compose --project-name "$project" --project-directory "$GITHUB_WORKSPACE" --env-file "$root/fixture.env" -f "$root/compose.yml" down --volumes --remove-orphans --timeout 15
  fi
  rm -rf -- "$root"
  echo CLEANUP_COMPLETE > "$out/cleanup.log"
  exit 0
fi
[[ "$mode" == start && ! -e "$root" ]] || exit 2
mkdir -m 700 "$root"
trap 'echo "FIXTURE_START_FAILED line=$LINENO" >&2' ERR
# Exact original Compose file, only loopback bind changes. Never source .env.
python3 - "$GITHUB_WORKSPACE/docker-compose.yml" "$root" "$lane" <<'PY'
import pathlib,sys,secrets,base64
src=pathlib.Path(sys.argv[1]).read_text(); out=pathlib.Path(sys.argv[2]);
for old,new in [('"5433:5432"','"127.0.0.1:5433:5432"'),('"8080:8080"','"127.0.0.1:8080:8080"')]:
    if src.count(old)!=1: raise SystemExit('unexpected Compose port layout')
    src=src.replace(old,new)
if src.count('      SPRING_PROFILES_ACTIVE: prod,json-logs') != 1: raise SystemExit('unexpected app environment layout')
if sys.argv[3] == 'admin':
    src=src.replace('      SPRING_PROFILES_ACTIVE: prod,json-logs', '      SPRING_PROFILES_ACTIVE: prod,json-logs\n      NEXACHAT_ADMIN_PHONES: "+84900000890"')
(out/'compose.yml').write_text(src)
values={'DATABASE_URL':'jdbc:postgresql://db:5432/nexachat','DATABASE_USER':'nexachat',
'DATABASE_PASSWORD':secrets.token_hex(24),'JWT_SECRET':secrets.token_hex(48),
'NEXACHAT_REFRESH_REPLAY_KEY':base64.b64encode(secrets.token_bytes(32)).decode(),
'NEXACHAT_STORAGE_PROVIDER':'local','NEXACHAT_MAIL_PROVIDER':'',
'NEXACHAT_GOOGLE_SIGNIN_ENABLED':'false','NEXACHAT_GOOGLE_SIGNUP_ENABLED':'false',
'FCM_ENABLED':'false','FIREBASE_REALTIME_ENABLED':'false','FIREBASE_CALL_STATUS_ENABLED':'false',
'NEXACHAT_SUMMARY_LLM_ENABLED':'false','NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED':'false','NEXACHAT_SUMMARY_LOCAL_LLM_ENABLED':'false',
'NEXACHAT_AVATAR_SWEEP_ENABLED':'false','NEXACHAT_RETENTION_ENABLED':'false','NEXACHAT_STREAKS_REMINDERS_ENABLED':'false'}
p=out/'fixture.env';p.write_text(''.join(k+'='+v+'\n' for k,v in values.items()));p.chmod(0o600)
PY
# timeout cannot invoke shell functions directly. Use an array of exact argv.
C=(env -i "PATH=$PATH" "HOME=$HOME" docker compose --project-name "$project" --project-directory "$GITHUB_WORKSPACE" --env-file "$root/fixture.env" -f "$root/compose.yml")
# Never echo this secret-bearing resolved config.
timeout --kill-after=5s 30s "${C[@]}" config --format json > "$root/config.json"
python3 - "$root/config.json" "$lane" <<'PY'
import json,sys
config=json.load(open(sys.argv[1])); services=config['services'];
assert set(services)=={'db','app'}
for name,host,target in [('db','5433',5432),('app','8080',8080)]:
    p=services[name]['ports']; assert len(p)==1 and p[0]['host_ip']=='127.0.0.1' and str(p[0]['published'])==host and int(p[0]['target'])==target
app=services['app']['environment']; assert app['DATABASE_URL']=='jdbc:postgresql://db:5432/nexachat'
assert app['NEXACHAT_STORAGE_PROVIDER']=='local'
assert app.get('NEXACHAT_ADMIN_PHONES','') == ('+84900000890' if sys.argv[2]=='admin' else '')
for k in ('FCM_ENABLED','FIREBASE_REALTIME_ENABLED','FIREBASE_CALL_STATUS_ENABLED','NEXACHAT_GOOGLE_SIGNIN_ENABLED','NEXACHAT_GOOGLE_SIGNUP_ENABLED','NEXACHAT_SUMMARY_LLM_ENABLED','NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED','NEXACHAT_SUMMARY_LOCAL_LLM_ENABLED','NEXACHAT_AVATAR_SWEEP_ENABLED','NEXACHAT_RETENTION_ENABLED','NEXACHAT_STREAKS_REMINDERS_ENABLED'):
    assert app[k]=='false', k
for k in ('FCM_SERVICE_ACCOUNT_JSON','NEXACHAT_STORAGE_S3_ACCESS_KEY_ID','NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY','NEXACHAT_SUMMARY_LLM_API_KEY','NEXACHAT_SUMMARY_LLM_FALLBACK_API_KEY','MAIL_SMTP_USERNAME','MAIL_SMTP_PASSWORD','RESEND_API_KEY','NEXACHAT_MAIL_PROVIDER'):
    assert not app.get(k), k
print('DISPOSABLE_COMPOSE_CONFIG_VERIFIED')
PY
timeout --kill-after=15s 15m "${C[@]}" build app
timeout --kill-after=10s 4m "${C[@]}" up -d --no-build db app
deadline=$((SECONDS+180))
until curl --noproxy '*' --silent --fail --max-time 4 http://127.0.0.1:8080/actuator/health/readiness >/dev/null; do
  ((SECONDS<deadline)) || { echo BLOCKED_BACKEND_READINESS; exit 1; }
  sleep 3
done
printf 'FIXTURE_BACKEND_READY\n' > "$out/startup.log"
