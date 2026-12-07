#!/usr/bin/env python3
"""E2E 결과(e2e/build/tc-results.jsonl)를 Notion에 기록한다.

- Test Cycle: 실행 회차 1행 (Run ID, 실행 이유, 커밋, 수행 시간)
- Test Run: TC마다 1행 (결과, 수행 시간, 실패 메시지). Test Case와 Test Cycle에 연결한다.

TC 하나에 테스트가 여러 개면 하나라도 실패하면 Fail, 실패 없이 중단(가정 불충족)이 있으면 Blocked,
전부 건너뛰면 Skipped, 그 밖에는 Pass로 합친다.

필요한 것
- 환경 변수 NOTION_TOKEN (Notion integration 토큰. 코드나 저장소에 넣지 않는다)
- Test Case, Test Run, Test Cycle DB를 integration에 공유
- Test Case는 Automation=Automated인 행만 TC ID로 찾는다

먼저 --dry-run으로 무엇이 기록될지 확인한 다음 실제로 기록한다.
"""
import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from collections import OrderedDict
from datetime import datetime, timedelta, timezone

NOTION_VERSION = "2022-06-28"
TEST_CASE_DB = "422fefeaacbb81e1a045e21517a952d4"
TEST_RUN_DB = "422fefeaacbb813ab4acdfd7dc812a49"
TEST_CYCLE_DB = "428fefeaacbb811bb99bc054b07fcfad"
KST = timezone(timedelta(hours=9))
TEXT_LIMIT = 1900  # Notion rich text 한 덩어리 최대 2000자
REASONS = ("코드 변경", "배포 전", "반복 측정", "전체 회귀")


def notion(method, path, body=None, retries=5):
    """Notion API 호출. 429(요청 과다)와 5xx는 기다렸다 다시 보낸다."""
    token = os.environ.get("NOTION_TOKEN")
    if not token:
        sys.exit("NOTION_TOKEN 환경 변수가 없습니다.")
    data = json.dumps(body).encode("utf-8") if body is not None else None
    for attempt in range(retries):
        request = urllib.request.Request(
            f"https://api.notion.com/v1{path}",
            data=data,
            method=method,
            headers={
                "Authorization": f"Bearer {token}",
                "Notion-Version": NOTION_VERSION,
                "Content-Type": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                time.sleep(0.35)  # 초당 3건 안팎으로 보낸다
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            detail = error.read().decode("utf-8", errors="replace")
            if error.code == 429 or error.code >= 500:
                wait = float(error.headers.get("Retry-After", 2 ** attempt))
                time.sleep(wait)
                continue
            sys.exit(f"Notion API 오류 {error.code} {path}: {detail}")
    sys.exit(f"Notion API 재시도 실패: {path}")


def text(value):
    return [{"type": "text", "text": {"content": (value or "")[:TEXT_LIMIT]}}]


def plain(rich):
    return "".join(part.get("plain_text", "") for part in rich or [])


def load_results(path):
    tests = []
    with open(path, encoding="utf-8") as file:
        for line in file:
            line = line.strip()
            if line:
                tests.append(json.loads(line))
    if not tests:
        sys.exit(f"결과가 비어 있습니다: {path}")
    return tests


def merge_by_tc(tests):
    """TC ID별로 테스트 결과를 합친다. TC ID가 없는 테스트는 따로 돌려준다."""
    by_tc = OrderedDict()
    no_tc = []
    for test in tests:
        if not test["tcId"]:
            no_tc.append(test)
            continue
        by_tc.setdefault(test["tcId"], []).append(test)

    merged = OrderedDict()
    for tc_id, items in by_tc.items():
        statuses = {item["status"] for item in items}
        if "FAILED" in statuses:
            result = "Fail"
        elif "ABORTED" in statuses:
            result = "Blocked"
        elif statuses == {"SKIPPED"}:
            result = "Skipped"
        else:
            result = "Pass"
        merged[tc_id] = {
            "result": result,
            "seconds": round(sum(item["durationMs"] for item in items) / 1000, 1),
            "paths": [item["path"] for item in items],
            # 통과한 테스트는 보통 메시지가 없다. 야간 회귀가 재시도로 통과시킨 테스트는 "재시도 후 통과" 메시지를 남기므로
            # 그 경우도 Actual Result에 실어 불안정한 TC를 Notion에서 찾을 수 있게 한다
            "messages": [f"{item['path']}\n{item['message']}" for item in items if item["message"]],
        }
    return merged, no_tc


def automated_test_cases():
    """Automation=Automated인 Test Case를 TC ID로 찾는다. 같은 TC ID가 둘 이상이면 멈춘다."""
    found = {}
    body = {"filter": {"property": "Automation", "select": {"equals": "Automated"}}, "page_size": 100}
    while True:
        page = notion("POST", f"/databases/{TEST_CASE_DB}/query", body)
        for row in page["results"]:
            props = row["properties"]
            tc_id = plain(props["TC ID"]["rich_text"]).strip()
            if not tc_id:
                continue
            if tc_id in found:
                sys.exit(f"Automated Test Case에 TC ID가 겹칩니다: {tc_id}. 노션에서 먼저 정리하세요.")
            found[tc_id] = {"id": row["id"], "name": plain(props["Test Case"]["title"])}
        if not page.get("has_more"):
            return found
        body["start_cursor"] = page["next_cursor"]


def main():
    parser = argparse.ArgumentParser(description="E2E 결과를 Notion Test Cycle과 Test Run에 기록")
    parser.add_argument("--results", default="e2e/build/tc-results.jsonl")
    parser.add_argument("--run-id", required=True, help="예: 2026-11-30-1030")
    parser.add_argument("--reason", default="코드 변경", choices=REASONS)
    parser.add_argument("--commit", default="")
    parser.add_argument("--build", default="", help="앱 버전. 예: 1.0.2+7")
    parser.add_argument("--started-epoch", type=int, default=int(time.time()))
    parser.add_argument("--duration", type=float, default=None, help="회차 전체 실행 시간(초)")
    parser.add_argument("--environment", default="iOS,Backend")
    parser.add_argument("--release-id", default="", help="연결할 Release 페이지 ID(선택)")
    parser.add_argument("--plan-id", default="", help="연결할 Test Plan 페이지 ID(선택)")
    parser.add_argument("--dry-run", action="store_true", help="Notion에 쓰지 않고 요약만 출력")
    args = parser.parse_args()

    merged, no_tc = merge_by_tc(load_results(args.results))
    counts = OrderedDict((name, 0) for name in ("Pass", "Fail", "Blocked", "Skipped"))
    for tc in merged.values():
        counts[tc["result"]] += 1
    print(f"TC {len(merged)}건: " + ", ".join(f"{k} {v}" for k, v in counts.items()))
    for tc_id, tc in merged.items():
        if tc["result"] != "Pass":
            print(f"  {tc_id} {tc['result']}")
    if no_tc:
        print(f"TC ID 없는 테스트 {len(no_tc)}건(회차 메모에만 기록): " + ", ".join(t["status"] for t in no_tc))
    if args.dry_run:
        return

    cases = automated_test_cases()
    unknown = [tc_id for tc_id in merged if tc_id not in cases]
    if unknown:
        print("경고: 노션 Automated TC에 없는 TC ID라 기록하지 않습니다: " + ", ".join(unknown))

    started = datetime.fromtimestamp(args.started_epoch, KST).isoformat(timespec="seconds")
    environments = [{"name": name.strip()} for name in args.environment.split(",") if name.strip()]
    memo_lines = [f"[{t['status']}] {t['path']}" for t in no_tc]
    if unknown:
        memo_lines.append("노션에 없는 TC ID: " + ", ".join(unknown))

    cycle_props = {
        "Cycle": {"title": text(f"{args.run_id} {args.reason}")},
        "Automation Run ID": {"rich_text": text(args.run_id)},
        "Executed At": {"date": {"start": started}},
        "실행 이유": {"select": {"name": args.reason}},
        "Execution Type": {"select": {"name": "Automated"}},
        "Environment": {"multi_select": environments},
        "Commit Hash": {"rich_text": text(args.commit)},
        "Build Version": {"rich_text": text(args.build)},
        "메모": {"rich_text": text("\n".join(memo_lines))},
    }
    if args.duration is not None:
        cycle_props["수행 시간(초)"] = {"number": args.duration}
    if args.release_id:
        cycle_props["Release"] = {"relation": [{"id": args.release_id}]}
    if args.plan_id:
        cycle_props["Test Plan"] = {"relation": [{"id": args.plan_id}]}
    cycle = notion("POST", "/pages", {"parent": {"database_id": TEST_CYCLE_DB}, "properties": cycle_props})
    print(f"Test Cycle 생성: {cycle['url']}")

    for tc_id, tc in merged.items():
        if tc_id not in cases:
            continue
        props = {
            "Run Record": {"title": text(f"{tc_id} {args.run_id}")},
            "Test Case": {"relation": [{"id": cases[tc_id]["id"]}]},
            "Test Cycle": {"relation": [{"id": cycle["id"]}]},
            "Result": {"select": {"name": tc["result"]}},
            "Execution Type": {"select": {"name": "Automated"}},
            "Environment": {"multi_select": environments},
            "Executed At": {"date": {"start": started}},
            "Automation Run ID": {"rich_text": text(args.run_id)},
            "Commit Hash": {"rich_text": text(args.commit)},
            "Build Version": {"rich_text": text(args.build)},
            "수행 시간(초)": {"number": tc["seconds"]},
            "TC Name Snapshot": {"rich_text": text(cases[tc_id]["name"])},
            "Execution Notes": {"rich_text": text("\n".join(tc["paths"]))},
        }
        if tc["messages"]:
            props["Actual Result"] = {"rich_text": text("\n\n".join(tc["messages"]))}
        if args.release_id:
            props["Release"] = {"relation": [{"id": args.release_id}]}
        notion("POST", "/pages", {"parent": {"database_id": TEST_RUN_DB}, "properties": props})
        print(f"  {tc_id} {tc['result']}")

    print("완료. 실패한 TC는 Test Run에서 '실패 원인'을 직접 고르고, 앱 결함이면 Defect를 만드세요.")


if __name__ == "__main__":
    main()
