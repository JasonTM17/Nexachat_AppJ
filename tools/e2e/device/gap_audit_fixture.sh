#!/usr/bin/env bash
# Invoke only on an isolated GitHub hosted runner; one new disposable fixture & AVD.
set -Eeuo pipefail
# Video is supplementary evidence, not a dependency of functional testing.
video_tools_available() {
  local tool
  for tool in Xvfb ffmpeg ffprobe xwininfo; do
    command -v "$tool" >/dev/null 2>&1 || return 1
  done
}
# The emulator can legitimately switch to bedtime after boot; all recognized
# baseline modes are supported by the campaign's exact snapshot/restore.
recognized_night_mode() {
  case "$1" in
    "Night mode: no"|"Night mode: yes"|"Night mode: auto"|"Night mode: custom_bedtime"|"Night mode: custom_schedule") return 0 ;;
    *) return 1 ;;
  esac
}
if [[ "${1:-}" == probe-night-mode ]]; then
  recognized_night_mode "${2:-}"
  exit
fi
# Read-only capability probe, also exercised against synthetic PATHs in selftest.
if [[ "${1:-}" == probe-video ]]; then
  if video_tools_available; then echo VIDEO_TOOLS_AVAILABLE; else echo VIDEO_TOOLS_UNAVAILABLE; fi
  exit 0
fi
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || { echo TERMINATION_TAG=BLOCKED_ENVIRONMENT; exit 2; }
mode=${1:?start, start-backend or cleanup}
root=${RUNNER_TEMP:?}/nexa-gap-private
out=${RUNNER_TEMP:?}/nexa-gap
project=nexa_gap_${GITHUB_RUN_ID:?}_${GITHUB_RUN_ATTEMPT:?}
mkdir -p "$out"
if [[ "$mode" == cleanup ]]; then
  failed=0
  if [[ -f "$root/emulator.pid" ]]; then
    pid=$(cat "$root/emulator.pid")
    if [[ "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null; then
      # Confirm exact owned AVD identity before emu kill; otherwise target host PID only.
      if [[ $(timeout 5s adb -s emulator-5554 emu avd name 2>/dev/null | head -1 | tr -d '\r') == nexachat-audit ]]; then
        # Diagnostic readback only on the owned disposable emulator; do not
        # treat missing diagnostics as a successful settings restore.
        if end_night=$(timeout 5s adb -s emulator-5554 shell cmd uimode night 2>/dev/null | tr -d '\r'); then
          printf 'NIGHT_MODE_BEFORE_DESTROY=%s\n' "$end_night" | tee -a "$out/cleanup.log"
        else
          echo NIGHT_MODE_BEFORE_DESTROY=NOT_AVAILABLE | tee -a "$out/cleanup.log"
        fi
        timeout 15s adb -s emulator-5554 emu kill || failed=1
      fi
      if kill -0 "$pid" 2>/dev/null; then
        # Do not affect unrelated PID reuse. Verify the command line contains our unique AVD path/name.
        if [[ -r "/proc/$pid/cmdline" ]] && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q -- 'nexachat-audit'; then
          kill -TERM "$pid" || failed=1
          deadline=$((SECONDS+12))
          while [[ -r "/proc/$pid/cmdline" ]] && kill -0 "$pid" 2>/dev/null && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q -- 'nexachat-audit'; do
            ((SECONDS<deadline)) || { failed=1; break; }
            sleep 1
          done
        fi
      fi
    fi
  fi
  if [[ -f "$root/xvfb.pid" ]]; then
    pid=$(cat "$root/xvfb.pid")
    if [[ "$pid" =~ ^[0-9]+$ && -r "/proc/$pid/cmdline" ]] && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q 'Xvfb :97'; then
      kill -TERM "$pid" || failed=1
    fi
  fi
  if [[ -f "$root/fixture.env" && -f "$root/compose.yml" ]]; then
    # Capture bounded sanitized server diagnostics before destroying the fixture.
    # Do not publish the env file, full config, raw DB or credentials.
    if ! timeout --kill-after=5s 25s env -i "PATH=$PATH" "HOME=$HOME" docker compose --project-name "$project" --project-directory "$GITHUB_WORKSPACE" --env-file "$root/fixture.env" -f "$root/compose.yml" logs --no-color --tail=3000 app 2>/dev/null |
      python3 -c 'import sys; sys.path.insert(0,"tools/e2e/device"); from stable_journeys import sanitize_text; print(sanitize_text(sys.stdin.read()))' > "$out/server-diagnostic.log"; then
      echo SERVER_LOG_UNAVAILABLE >> "$out/cleanup.log"
    fi
    timeout --kill-after=5s 80s env -i "PATH=$PATH" "HOME=$HOME" docker compose --project-name "$project" --project-directory "$GITHUB_WORKSPACE" --env-file "$root/fixture.env" -f "$root/compose.yml" down --volumes --remove-orphans --timeout 15 >/dev/null 2>&1 || failed=1
  fi
  # No secret-bearing config/artifact; isolated runner will be destroyed.
  rm -rf -- "$root"
  if ((failed)); then echo TERMINATION_TAG=CLEANUP_FAILED | tee -a "$out/cleanup.log"; exit 1; fi
  echo TERMINATION_TAG=CLEANUP_COMPLETE | tee -a "$out/cleanup.log"; exit 0
fi
[[ ( "$mode" == start || "$mode" == start-backend ) && ! -e "$root" ]] || { echo TERMINATION_TAG=FAIL_HARNESS; exit 2; }
if [[ "$mode" == start ]]; then : "${ANDROID_HOME:?}"; fi
mkdir -m 700 "$root"
trap 'echo "TERMINATION_TAG=BLOCKED_ENVIRONMENT step=fixture-start line=$LINENO" >&2' ERR
# Original Compose with loopback ports, fresh identity labels and explicit recall fixture. Never source .env.
python3 - "$GITHUB_WORKSPACE/docker-compose.yml" "$root" <<'PY'
import pathlib,sys,secrets,base64,uuid,os
src=pathlib.Path(sys.argv[1]).read_text(); out=pathlib.Path(sys.argv[2]);
for old,new in [('"5433:5432"','"127.0.0.1:5433:5432"'),('"8080:8080"','"127.0.0.1:8080:8080"')]:
    if src.count(old)!=1: raise SystemExit('unexpected Compose port layout')
    src=src.replace(old,new)
fixture_id=str(uuid.uuid4())
recall=os.environ.get('GAP_RECALL_WINDOW','PT24H')
if recall not in ('PT24H','PT1M'): raise SystemExit('invalid recall fixture window')
if src.count('\n  db:\n')!=1 or src.count('      NEXACHAT_STORAGE_PROVIDER:')!=1: raise SystemExit('unexpected Compose anchor')
src=src.replace('\n  db:\n','\n  db:\n    labels:\n      io.nexachat.e2e.fixture: "'+fixture_id+'"\n      io.nexachat.e2e.db: "nexachat"\n',1)
src=src.replace('      NEXACHAT_STORAGE_PROVIDER:', '      NEXACHAT_MESSAGE_RECALL_WINDOW: "'+recall+'"\n      NEXACHAT_STORAGE_PROVIDER:',1)
mail=os.environ.get('GAP_MAIL','0')
if mail not in ('0','1'): raise SystemExit('invalid mail fixture')
if mail=='1':
    srv='  mailpit:\n    image: axllent/mailpit\n    ports:\n      - "127.0.0.1:18025:8025"\n    environment:\n      MP_SMTP_AUTH_ACCEPT_ANY: "true"\n      MP_SMTP_AUTH_ALLOW_INSECURE: "true"\n'
    if src.count('services:\n')!=1: raise SystemExit('unexpected Compose services anchor')
    src=src.replace('services:\n','services:\n'+srv,1)
    src=src.replace('      NEXACHAT_STORAGE_PROVIDER:', '      SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE: "false"\n      SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED: "false"\n      NEXACHAT_STORAGE_PROVIDER:',1)
(out/'fixture-id').write_text(fixture_id)
(out/'compose.yml').write_text(src)
values={'DATABASE_URL':'jdbc:postgresql://db:5432/nexachat','DATABASE_USER':'nexachat',
'DATABASE_PASSWORD':secrets.token_hex(24),'JWT_SECRET':secrets.token_hex(48),
'NEXACHAT_REFRESH_REPLAY_KEY':base64.b64encode(secrets.token_bytes(32)).decode(),
'NEXACHAT_STORAGE_PROVIDER':'local','NEXACHAT_MAIL_PROVIDER':'',
'NEXACHAT_GOOGLE_SIGNIN_ENABLED':'false','NEXACHAT_GOOGLE_SIGNUP_ENABLED':'false',
'FCM_ENABLED':'false','FIREBASE_REALTIME_ENABLED':'false','FIREBASE_CALL_STATUS_ENABLED':'false',
'NEXACHAT_SUMMARY_LLM_ENABLED':'false','NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED':'false','NEXACHAT_SUMMARY_LOCAL_LLM_ENABLED':'false',
'NEXACHAT_AVATAR_SWEEP_ENABLED':'false','NEXACHAT_RETENTION_ENABLED':'false','NEXACHAT_STREAKS_REMINDERS_ENABLED':'false'}
if mail=='1':
    values.update(NEXACHAT_MAIL_PROVIDER='smtp', MAIL_SMTP_HOST='mailpit', MAIL_SMTP_PORT='1025',
                  MAIL_SMTP_USERNAME='e2e-mailpit', MAIL_SMTP_PASSWORD='e2e-mailpit', MAIL_FROM='nexachat@example.test')
p=out/'fixture.env';p.write_text(''.join(k+'='+v+'\n' for k,v in values.items()));p.chmod(0o600)
PY
# timeout cannot invoke shell functions directly. Use an array of exact argv.
C=(env -i "PATH=$PATH" "HOME=$HOME" docker compose --project-name "$project" --project-directory "$GITHUB_WORKSPACE" --env-file "$root/fixture.env" -f "$root/compose.yml")
# Never echo this secret-bearing resolved config.
timeout --kill-after=5s 30s "${C[@]}" config --format json > "$root/config.json"
python3 - "$root/config.json" <<'PY'
import json,sys,os
config=json.load(open(sys.argv[1])); services=config['services'];
mail=os.environ.get('GAP_MAIL','0')=='1'
assert set(services)==({'db','app','mailpit'} if mail else {'db','app'})
for name,host,target in [('db','5433',5432),('app','8080',8080)]:
    p=services[name]['ports']; assert len(p)==1 and p[0]['host_ip']=='127.0.0.1' and str(p[0]['published'])==host and int(p[0]['target'])==target
app=services['app']['environment']; assert app['DATABASE_URL']=='jdbc:postgresql://db:5432/nexachat'
assert app['NEXACHAT_STORAGE_PROVIDER']=='local'
for k in ('FCM_ENABLED','FIREBASE_REALTIME_ENABLED','FIREBASE_CALL_STATUS_ENABLED','NEXACHAT_GOOGLE_SIGNIN_ENABLED','NEXACHAT_GOOGLE_SIGNUP_ENABLED','NEXACHAT_SUMMARY_LLM_ENABLED','NEXACHAT_SUMMARY_LLM_FALLBACK_ENABLED','NEXACHAT_SUMMARY_LOCAL_LLM_ENABLED','NEXACHAT_AVATAR_SWEEP_ENABLED','NEXACHAT_RETENTION_ENABLED','NEXACHAT_STREAKS_REMINDERS_ENABLED'):
    assert app[k]=='false', k
for k in ('FCM_SERVICE_ACCOUNT_JSON','NEXACHAT_STORAGE_S3_ACCESS_KEY_ID','NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY','NEXACHAT_SUMMARY_LLM_API_KEY','NEXACHAT_SUMMARY_LLM_FALLBACK_API_KEY','RESEND_API_KEY'):
    assert not app.get(k), k
if mail:
    p=services['mailpit']['ports']; assert len(p)==1 and p[0]['host_ip']=='127.0.0.1' and str(p[0]['published'])=='18025' and int(p[0]['target'])==8025
    assert services['mailpit']['environment']=={'MP_SMTP_AUTH_ACCEPT_ANY':'true','MP_SMTP_AUTH_ALLOW_INSECURE':'true'}
    for k,v in {'NEXACHAT_MAIL_PROVIDER':'smtp','MAIL_SMTP_HOST':'mailpit','MAIL_SMTP_PORT':'1025','MAIL_SMTP_USERNAME':'e2e-mailpit','MAIL_SMTP_PASSWORD':'e2e-mailpit','MAIL_FROM':'nexachat@example.test','SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE':'false','SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED':'false'}.items():
        assert app.get(k)==v,k
else:
    for k in ('MAIL_SMTP_USERNAME','MAIL_SMTP_PASSWORD','NEXACHAT_MAIL_PROVIDER'): assert not app.get(k),k
assert app['NEXACHAT_MESSAGE_RECALL_WINDOW'] in ('PT1M','PT24H')
assert services['db']['labels']['io.nexachat.e2e.db']=='nexachat'
print('DISPOSABLE_COMPOSE_CONFIG_VERIFIED')
PY
# Prepare API36 first only for the device lane.
if [[ "$mode" == start ]]; then
[[ -e /dev/kvm ]] || { echo TERMINATION_TAG=BLOCKED_KVM; exit 2; }
sudo chmod 0666 /dev/kvm
sdk="$ANDROID_HOME"; export PATH="$sdk/emulator:$sdk/platform-tools:$sdk/cmdline-tools/latest/bin:$PATH"
command -v sdkmanager; command -v avdmanager
image='system-images;android-36;google_apis;x86_64'
timeout --kill-after=10s 10m sdkmanager --install emulator platform-tools "$image"
timeout 30s emulator -accel-check
export ANDROID_USER_HOME="$root/android-user"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
unset ANDROID_SDK_HOME
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME"
printf 'ANDROID_AVD_HOME=%s\nANDROID_USER_HOME=%s\nANDROID_SDK_HOME=\n' "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME" >> "$GITHUB_ENV"
printf '%s\n' "$sdk/emulator" "$sdk/platform-tools" >> "$GITHUB_PATH"
printf 'no\n' | timeout --kill-after=5s 90s avdmanager create avd --force --name nexachat-audit --package "$image" --path "$ANDROID_AVD_HOME/nexachat-audit.avd"
test -s "$ANDROID_AVD_HOME/nexachat-audit.ini"
test -s "$ANDROID_AVD_HOME/nexachat-audit.avd/config.ini"
grep -Fx "path=$ANDROID_AVD_HOME/nexachat-audit.avd" "$ANDROID_AVD_HOME/nexachat-audit.ini"
timeout 15s emulator -list-avds | grep -Fx nexachat-audit
fi
# Cold disposable DB/API; fail closed on bounded build.
timeout --kill-after=15s 15m "${C[@]}" build app
services=(db app)
if [[ "${GAP_MAIL:-0}" == 1 ]]; then services+=(mailpit); fi
timeout --kill-after=10s 4m "${C[@]}" up -d --no-build "${services[@]}"
if [[ "${GAP_MAIL:-0}" == 1 ]]; then
  deadline=$((SECONDS+60))
  until curl --noproxy '*' --silent --fail --max-time 4 http://127.0.0.1:18025/api/v1/messages >/dev/null; do
    ((SECONDS<deadline)) || { echo TERMINATION_TAG=BLOCKED_MAILPIT_READINESS; exit 1; }; sleep 2
  done
  printf '%s\n' GAP_MAIL_READY=1 GAP_MAIL_HTTP=http://127.0.0.1:18025 >> "$GITHUB_ENV"
fi
# Wait for real Flyway migrated service and seed only this project database.
deadline=$((SECONDS+180))
until curl --silent --fail --max-time 4 http://127.0.0.1:8080/actuator/health/readiness >/dev/null; do ((SECONDS<deadline)) || { echo TERMINATION_TAG=BLOCKED_BACKEND_READINESS; exit 1; }; sleep 3; done
timeout --kill-after=5s 60s "${C[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U nexachat -d nexachat < "$GITHUB_WORKSPACE/demo/seed.sql" > /dev/null
# Require exact seeded count; no secret or production data logged.
count=$(timeout 15s "${C[@]}" exec -T db psql -At -U nexachat -d nexachat -c "SELECT count(*) FROM users WHERE phone IN ('+84900000001','+84900000002','+84900000003','+84900000004')")
[[ "$count" == 4 ]]
db_id=$(timeout 15s "${C[@]}" ps -q db)
[[ "$db_id" =~ ^[a-f0-9]{64}$ ]]
fixture_id=$(cat "$root/fixture-id")
export NEXACHAT_E2E_FIXTURE_ID="$fixture_id" NEXACHAT_E2E_DB_CONTAINER="$db_id" NEXACHAT_E2E_DB_NAME=nexachat NEXACHAT_E2E_REMINDER_DB=nexachat
python3 - <<'PY'
import sys,os
sys.path.insert(0,'tools/e2e')
from fixture_db import attest_fixture_db
attest_fixture_db(os.environ['NEXACHAT_E2E_DB_CONTAINER'],'nexachat')
print('DISPOSABLE_DB_IDENTITY_ATTESTED')
PY
printf 'NEXACHAT_E2E_FIXTURE_ID=%s\nNEXACHAT_E2E_DB_CONTAINER=%s\nNEXACHAT_E2E_DB_NAME=nexachat\nNEXACHAT_E2E_REMINDER_DB=nexachat\n' "$fixture_id" "$db_id" >> "$GITHUB_ENV"
echo DISPOSABLE_BACKEND_READY_SEEDED_4
if [[ "$mode" == start-backend ]]; then
  echo TERMINATION_TAG=FIXTURE_BACKEND_READY
  exit 0
fi
# Refuse any pre-existing serial/device; exact owned PID retained for cleanup.
if timeout 10s adb -s emulator-5554 get-state >/dev/null 2>&1; then echo TERMINATION_TAG=RESOURCE_CONFLICT; exit 1; fi
window=(-no-window)
if video_tools_available; then
  Xvfb :97 -screen 0 1400x2100x24 -nolisten tcp > "$out/xvfb.log" 2>&1 &
  xvfb_pid=$!; printf '%s\n' "$xvfb_pid" > "$root/xvfb.pid"
  export DISPLAY=:97
  sleep 2
  if kill -0 "$xvfb_pid" 2>/dev/null && xwininfo -root >/dev/null 2>&1; then
    window=()
    printf 'DISPLAY=:97\n' >> "$GITHUB_ENV"
  else
    echo VIDEO_NOT_AVAILABLE_WINDOW
  fi
else
  echo VIDEO_NOT_AVAILABLE_TOOLS
fi
emulator -avd nexachat-audit -port 5554 "${window[@]}" -no-audio -no-snapshot -gpu swiftshader_indirect -memory 2048 -camera-back none -camera-front none -accel on > "$out/emulator.log" 2>&1 &
pid=$!; printf '%s\n' "$pid" > "$root/emulator.pid"
deadline=$((SECONDS+240))
while :; do
  kill -0 "$pid" 2>/dev/null || { echo TERMINATION_TAG=BLOCKED_EMULATOR_EXITED; tail -40 "$out/emulator.log"; exit 1; }
  state=$(timeout 5s adb -s emulator-5554 get-state 2>/dev/null || :)
  if [[ "$state" == device ]] && [[ $(timeout 5s adb -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || :) == 1 ]]; then break; fi
  ((SECONDS<deadline)) || { echo TERMINATION_TAG=TIMEOUT_EMULATOR_BOOT; tail -40 "$out/emulator.log"; exit 1; }; sleep 3
done
[[ $(timeout 10s adb -s emulator-5554 emu avd name | head -1 | tr -d '\r') == nexachat-audit ]]
[[ $(timeout 10s adb -s emulator-5554 shell getprop ro.build.version.sdk | tr -d '\r') == 36 ]]
timeout 15s adb -s emulator-5554 shell input keyevent 82
timeout 15s adb -s emulator-5554 shell wm size 1080x1920
timeout 15s adb -s emulator-5554 shell wm density 420
# Snapshot a recognized mode after owned-AVD and SDK attestation. Ordinary
# journeys do not require a particular appearance; the accessibility sweep
# separately drives and verifies every requested night/font/locale variant.
# Do not race Android's bedtime scheduler by forcing a redundant global mode.
night_before=$(timeout 15s adb -s emulator-5554 shell cmd uimode night | tr -d '\r')
printf 'NIGHT_MODE_FIXTURE_BASELINE=%s\n' "$night_before"
recognized_night_mode "$night_before" || { echo TERMINATION_TAG=BLOCKED_NIGHT_MODE_READ; exit 1; }
echo TERMINATION_TAG=FIXTURE_AND_EMULATOR_READY


