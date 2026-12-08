#!/usr/bin/env bash
# e2e_retry.py가 실패한 TC 클래스만 골라 내고, 재시도로 통과한 테스트를 "재시도 후 통과"로 남기며
# 재시도 후에도 실패한 테스트는 실패로 유지하는지 확인한다(야간 회귀의 Defect 등록 기준).
set -euo pipefail

PROJECT_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
SCRIPT="$PROJECT_ROOT/scripts/e2e_retry.py"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

fail() { echo "FAIL: $1" >&2; exit 1; }

mkdir -p "$WORK/xml"
cat > "$WORK/xml/TEST-a.xml" <<'XML'
<testsuite>
  <testcase classname="com.lingko.e2e.tests.EvaluationFlowTest$TransientFailure" name="a"><failure message="x"/></testcase>
  <testcase classname="com.lingko.e2e.tests.EvaluationFlowTest$TransientFailure" name="b"><failure message="y"/></testcase>
  <testcase classname="com.lingko.e2e.tests.HomeScreenTest$Ok" name="c"/>
</testsuite>
XML
cat > "$WORK/xml/TEST-b.xml" <<'XML'
<testsuite>
  <testcase classname="com.lingko.e2e.tests.ReviewScreenTest$NewestFirst" name="d"><error message="z"/></testcase>
</testsuite>
XML

classes=$(python3 "$SCRIPT" failed-classes --results-dir "$WORK/xml")
[[ "$classes" == $'com.lingko.e2e.tests.EvaluationFlowTest$TransientFailure\ncom.lingko.e2e.tests.ReviewScreenTest$NewestFirst' ]] \
  || fail "실패 클래스 목록이 중복 없이 순서대로 나와야 한다: $classes"

cat > "$WORK/first.jsonl" <<'JSON'
{"tcId":"TC-001","path":"A > ok","status":"SUCCESSFUL","durationMs":1,"message":""}
{"tcId":"TC-002","path":"B > flaky","status":"FAILED","durationMs":2,"message":"Timeout"}
{"tcId":"TC-003","path":"C > broken","status":"FAILED","durationMs":3,"message":"expected 3"}
JSON
cat > "$WORK/retry.jsonl" <<'JSON'
{"tcId":"TC-002","path":"B > flaky","status":"SUCCESSFUL","durationMs":5,"message":""}
{"tcId":"TC-003","path":"C > broken","status":"FAILED","durationMs":6,"message":"expected 3 again"}
JSON

out=$(python3 "$SCRIPT" merge --first "$WORK/first.jsonl" --retry "$WORK/retry.jsonl" --out "$WORK/merged.jsonl")
grep -q "재시도 후 통과 1건, 재시도 후에도 실패 1건" <<<"$out" || fail "요약이 맞지 않다: $out"
python3 - "$WORK/merged.jsonl" <<'PY' || fail "병합 결과가 맞지 않다"
import json, sys
rows = {r["path"]: r for r in map(json.loads, open(sys.argv[1], encoding="utf-8"))}
assert list(rows) == ["A > ok", "B > flaky", "C > broken"]
assert rows["A > ok"]["status"] == "SUCCESSFUL"
assert rows["B > flaky"]["status"] == "SUCCESSFUL"
assert rows["B > flaky"]["message"] == "재시도 후 통과 (첫 실패: Timeout)"
assert rows["C > broken"]["status"] == "FAILED"
assert rows["C > broken"]["message"] == "expected 3 again"
PY

echo "PASS: e2e-retry"
