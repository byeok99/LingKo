#!/usr/bin/env bash
# E2E 전체를 실행하고 결과를 Notion(Test Cycle 1행 + Test Run TC별 1행)에 기록한다.
# 테스트가 하나라도 실패하면 0이 아닌 코드로 끝나므로 배포 전 관문으로 쓸 수 있다.
#
# 사용: scripts/e2e-run.sh [실행 이유]
#   실행 이유: 코드 변경(기본) | 배포 전 | 반복 측정 | 전체 회귀
#
# 환경 변수(선택)
#   START_BACKEND=1   Backend(local,e2e)를 이 스크립트가 띄운다. 기본은 이미 떠 있다고 본다
#   BUILD_APP=1       E2E 앱을 다시 빌드해 시뮬레이터에 설치한다. 기본은 설치된 앱을 쓴다
#   SKIP_NOTION=1     Notion 기록을 건너뛴다
#   NOTION_DRY_RUN=1  Notion에 쓰지 않고 기록될 내용만 출력한다
#   IOS_DEVICE        시뮬레이터 이름(기본: iPhone 15 LingKo, BaseTest와 같게)
#   LINGKO_API_BASE_URL  Backend 주소(기본: http://127.0.0.1:8080)
#   EXTRA_DART_DEFINES   BUILD_APP=1일 때 더 넘길 --dart-define 값들
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REASON="${1:-코드 변경}"
DEVICE="${IOS_DEVICE:-iPhone 15 LingKo}"
API_BASE_URL="${LINGKO_API_BASE_URL:-http://127.0.0.1:8080}"
API_PORT="${API_BASE_URL##*:}"
APPIUM_URL="http://127.0.0.1:4723"
RUN_ID="$(date +%Y-%m-%d-%H%M)"
LOG_DIR="$ROOT/e2e/build/run-logs"
mkdir -p "$LOG_DIR"

STARTED_BACKEND=0
APPIUM_PID=""

cleanup() {
  if [[ -n "$APPIUM_PID" ]]; then
    kill "$APPIUM_PID" 2>/dev/null || true
  fi
  if [[ "$STARTED_BACKEND" == "1" ]]; then
    # bootRun은 Gradle이 따로 띄운 JVM이라 포트를 잡은 프로세스를 끈다
    pids="$(lsof -ti "tcp:$API_PORT" 2>/dev/null || true)"
    if [[ -n "$pids" ]]; then
      kill $pids 2>/dev/null || true
    fi
  fi
}
trap cleanup EXIT

wait_for() {
  local url="$1" name="$2"
  for _ in $(seq 1 90); do
    if curl -fs "$url" >/dev/null 2>&1; then
      return 0
    fi
    sleep 2
  done
  echo "$name 응답이 없습니다: $url" >&2
  exit 70
}

echo "== LingKo E2E $RUN_ID ($REASON)"

# 1. Backend (local,e2e 프로필)
if [[ "${START_BACKEND:-0}" == "1" ]]; then
  echo "-- Backend 실행 (로그: $LOG_DIR/backend-$RUN_ID.log)"
  (cd "$ROOT/backend" && SPRING_PROFILES_ACTIVE=local,e2e ./gradlew bootRun >"$LOG_DIR/backend-$RUN_ID.log" 2>&1) &
  STARTED_BACKEND=1
fi
wait_for "$API_BASE_URL/actuator/health" "Backend(local,e2e)"

# 2. 시뮬레이터
echo "-- 시뮬레이터 준비: $DEVICE"
xcrun simctl boot "$DEVICE" 2>/dev/null || true
xcrun simctl bootstatus "$DEVICE" -b >/dev/null

# 3. E2E 앱 (선택)
if [[ "${BUILD_APP:-0}" == "1" ]]; then
  echo "-- E2E 앱 빌드와 설치"
  (cd "$ROOT/app" && flutter build ios --simulator --debug -t lib/main_e2e.dart \
    --dart-define="LINGKO_API_BASE_URL=$API_BASE_URL" ${EXTRA_DART_DEFINES:-}) || exit 71
  xcrun simctl install "$DEVICE" "$ROOT/app/build/ios/iphonesimulator/Runner.app" || exit 71
fi

# 4. Appium (이미 떠 있으면 그대로 쓴다)
if ! curl -fs "$APPIUM_URL/status" >/dev/null 2>&1; then
  echo "-- Appium 실행 (로그: $LOG_DIR/appium-$RUN_ID.log)"
  appium >"$LOG_DIR/appium-$RUN_ID.log" 2>&1 &
  APPIUM_PID=$!
  wait_for "$APPIUM_URL/status" "Appium"
fi

# 5. 테스트. --rerun: 코드가 그대로여도 Gradle이 UP-TO-DATE로 건너뛰지 않게 한다
COMMIT="$(git -C "$ROOT" rev-parse --short HEAD)"
if ! git -C "$ROOT" diff --quiet HEAD -- 2>/dev/null; then
  COMMIT="$COMMIT-dirty"  # 커밋하지 않은 변경이 있으면 표시한다
fi
BUILD_VERSION="$(grep '^version:' "$ROOT/app/pubspec.yaml" | awk '{print $2}')"
STARTED_EPOCH="$(date +%s)"

echo "-- 테스트 실행 (커밋 $COMMIT, 앱 $BUILD_VERSION)"
(cd "$ROOT/e2e" && ./gradlew test --rerun --continue)
TEST_EXIT=$?
DURATION=$(( $(date +%s) - STARTED_EPOCH ))
echo "-- 테스트 종료 코드 $TEST_EXIT, ${DURATION}초"

# 6. Notion 기록
if [[ "${SKIP_NOTION:-0}" != "1" ]]; then
  # macOS 기본 bash 3.2는 set -u에서 빈 배열을 쓰면 멈추므로 문자열로 넘긴다
  DRY_RUN_ARG=""
  if [[ "${NOTION_DRY_RUN:-0}" == "1" ]]; then
    DRY_RUN_ARG="--dry-run"
  fi
  python3 "$ROOT/scripts/e2e_to_notion.py" \
    --results "$ROOT/e2e/build/tc-results.jsonl" \
    --run-id "$RUN_ID" \
    --reason "$REASON" \
    --commit "$COMMIT" \
    --build "$BUILD_VERSION" \
    --started-epoch "$STARTED_EPOCH" \
    --duration "$DURATION" \
    ${DRY_RUN_ARG:+"$DRY_RUN_ARG"} || echo "Notion 기록 실패. 결과 파일은 e2e/build/tc-results.jsonl에 있습니다." >&2
fi

exit "$TEST_EXIT"
