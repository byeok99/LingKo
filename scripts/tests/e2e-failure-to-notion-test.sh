#!/usr/bin/env bash
# e2e_failure_to_notion.py가 FAILED 결과로만 Defect 내용을 만들고, 실패가 없거나 토큰이 없으면
# Notion을 호출하지 않고 0으로 끝나는지 확인한다(CI 결과를 리포트 단계가 바꾸면 안 된다).
set -euo pipefail

PROJECT_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
SCRIPT="$PROJECT_ROOT/scripts/e2e_failure_to_notion.py"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

fail() { echo "FAIL: $1" >&2; exit 1; }

cat > "$WORK/failed.jsonl" <<'JSON'
{"tcId":"","path":"EvaluationSmokeTest > 결과 점수가 보인다","status":"FAILED","durationMs":30000,"message":"TimeoutException: Daily"}
{"tcId":"","path":"EvaluationSmokeTest > 다른 테스트","status":"SUCCESSFUL","durationMs":10,"message":""}
JSON
cat > "$WORK/passed.jsonl" <<'JSON'
{"tcId":"","path":"EvaluationSmokeTest > 결과 점수가 보인다","status":"SUCCESSFUL","durationMs":20000,"message":""}
JSON

out=$(python3 "$SCRIPT" --results "$WORK/failed.jsonl" --sha 2dac9cef807561 --context "PR #184" \
  --run-url https://example.invalid/runs/1 --ios-version 18.6 --dry-run)
grep -q '\[E2E smoke\] EvaluationSmokeTest 실패 · PR #184 @2dac9ce' <<<"$out" || fail "제목에 테스트·맥락·짧은 SHA가 없다"
grep -q 'TimeoutException: Daily' <<<"$out" || fail "실제 결과에 실패 메시지가 없다"
grep -q '다른 테스트' <<<"$out" && fail "통과한 테스트가 리포트에 섞였다"
grep -q '"자동화 실행"' <<<"$out" || fail "발견 경로가 자동화 실행이 아니다"
for name in 결함 상태 우선순위 심각도 "발견 경로" 보고일 환경 "재현 절차" "기대 결과" "실제 결과" "증거 자료"; do
  grep -q "\"$name\"" <<<"$out" || fail "Defect DB 속성 '$name'이 등록 내용에 없다"
done

# DB 속성 이름이 바뀌면 등록하지 않고 빠진 이름을 알려야 한다(조용히 400으로 실패하지 않게)
missing=$(cd "$PROJECT_ROOT/scripts" && python3 -c '
import e2e_failure_to_notion as m
print(",".join(m.missing_properties({"properties": {name: {} for name in m.PROP.values() if name != "상태"}})))
print(",".join(m.missing_properties({"properties": {name: {} for name in m.PROP.values()}})) or "none")
')
[[ "$missing" == $'상태\nnone' ]] || fail "속성 이름 대조 결과가 예상과 다르다: $missing"

out=$(python3 "$SCRIPT" --results "$WORK/passed.jsonl" --context develop)
grep -q 'FAILED 테스트가 없어' <<<"$out" || fail "실패가 없는데 리포트를 만들려 했다"

out=$(env -u NOTION_TOKEN python3 "$SCRIPT" --results "$WORK/failed.jsonl" --context develop)
grep -q 'NOTION_TOKEN이 없어' <<<"$out" || fail "토큰이 없을 때 건너뛰지 않았다"

echo "PASS: e2e-failure-to-notion"
