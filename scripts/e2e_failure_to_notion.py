#!/usr/bin/env python3
"""E2E smoke 실패를 Notion QA의 Defect DB에 버그 리포트 1건으로 올린다.

CI(.github/workflows/e2e-smoke.yml)가 develop 병합 뒤 스모크 테스트 단계가 실패했을 때만 부른다(PR 실패는 제외). 준비 단계(MySQL·빌드·Appium)
실패는 제품 결함이 아니므로 올리지 않는다. 결과 파일(smoke-results.jsonl)에서 FAILED 테스트를 읽어
재현 단계·기대 결과·실제 결과·환경·증거(실행 링크)를 채우고 Status=Open, 발견 경로=자동화 실행으로 만든다.

자동 등록이라 원인은 비워 둔다. 분석해 보니 CI 환경 문제나 flaky였다면 Status를 Rejected로 바꾼다.

같은 커밋의 재실행(GitHub의 Re-run)이 다시 실패해도 Defect가 쌓이지 않도록, 제목에 넣은 커밋 SHA로
열린(Open·In Progress·Retest) Defect를 찾아 이미 있으면 새로 만들지 않는다.

필요한 것
- 환경 변수 NOTION_TOKEN (CI에서는 저장소 secret. 없으면 경고만 남기고 0으로 끝내 CI 결과를 바꾸지 않는다)
- Defect DB를 integration에 공유
"""
import argparse
import json
import os
import sys
from datetime import datetime

from e2e_to_notion import KST, notion, text

DEFECT_DB = "422fefeaacbb81048edcc4b29e39c8dc"
# 이 상태의 Defect가 있으면 아직 처리 중인 같은 실패로 본다
OPEN_STATUSES = ("Open", "In Progress", "Retest")
STEPS = """1. Backend를 local,e2e 프로필로 실행한다(평가 worker 같은 프로세스).
2. E2E 앱(lib/main_e2e.dart, 가짜 녹음기)을 iOS 시뮬레이터에 설치한다.
3. 평가 기회 5회, 평가 기록 0건으로 맞춘다.
4. 홈 → 추천 문장 선택 → 녹음 → 제출 → 평가 대기 → 결과 점수 → 기회 1회 차감 → 기록 탭 새 기록 순서로 진행한다.
로컬 재현: cd e2e && ./gradlew smokeTest"""


def failed_tests(path):
    """결과 파일에서 FAILED 행만 돌려준다. 파일이 없으면(테스트가 시작도 못 함) 빈 목록이다."""
    if not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as file:
        rows = [json.loads(line) for line in file if line.strip()]
    return [row for row in rows if row.get("status") == "FAILED"]


def short_sha(sha):
    return (sha or "unknown")[:7]


def build_properties(failures, args, now):
    first = failures[0]
    # 경로는 "클래스 > 표시 이름"이다. 기대 결과는 표시 이름이 문장으로 설명한다
    expected = "\n".join(row["path"].split(" > ")[-1] for row in failures)
    actual = "\n\n".join(f"[{row['path']}]\n{row.get('message', '')}" for row in failures)
    title = f"[E2E smoke] {first['path'].split(' > ')[0]} 실패 · {args.context} @{short_sha(args.sha)}"
    environment = (
        f"GitHub Actions {args.runner} · iOS {args.ios_version} 시뮬레이터 · Backend local,e2e"
        f" · {args.context} · commit {short_sha(args.sha)}"
    )
    return {
        "Defect": {"title": text(title)},
        "Status": {"select": {"name": "Open"}},
        "Priority": {"select": {"name": "High"}},
        "Severity": {"select": {"name": "Major"}},
        "발견 경로": {"select": {"name": "자동화 실행"}},
        "Reported At": {"date": {"start": now.isoformat(timespec="seconds")}},
        "Environment": {"rich_text": text(environment)},
        "Steps to Reproduce": {"rich_text": text(STEPS)},
        "Expected Result": {"rich_text": text(expected)},
        "Actual Result": {"rich_text": text(actual)},
        "Evidence": {"url": args.run_url or None},
    }


def existing_open_defect(sha):
    """같은 커밋으로 이미 올린 처리 중 Defect의 URL. 없으면 None."""
    body = {
        "filter": {
            "and": [
                {"property": "Defect", "title": {"contains": f"@{short_sha(sha)}"}},
                {"property": "Defect", "title": {"starts_with": "[E2E smoke]"}},
                {"or": [{"property": "Status", "select": {"equals": s}} for s in OPEN_STATUSES]},
            ]
        },
        "page_size": 1,
    }
    results = notion("POST", f"/databases/{DEFECT_DB}/query", body).get("results", [])
    return results[0]["url"] if results else None


def main():
    parser = argparse.ArgumentParser(description="E2E smoke 실패를 Notion Defect로 등록")
    parser.add_argument("--results", default="e2e/build/smoke-results.jsonl")
    parser.add_argument("--sha", default=os.environ.get("GITHUB_SHA", ""))
    parser.add_argument("--context", required=True, help="예: develop")
    parser.add_argument("--run-url", default="")
    parser.add_argument("--runner", default="macos-15")
    parser.add_argument("--ios-version", default="")
    parser.add_argument("--dry-run", action="store_true", help="Notion에 쓰지 않고 올릴 내용만 출력")
    args = parser.parse_args()

    failures = failed_tests(args.results)
    if not failures:
        print(f"FAILED 테스트가 없어 Defect를 만들지 않습니다: {args.results}")
        return 0

    properties = build_properties(failures, args, datetime.now(KST))
    if args.dry_run:
        print(json.dumps(properties, ensure_ascii=False, indent=1))
        return 0

    if not os.environ.get("NOTION_TOKEN"):
        # secret이 없는 환경(포크 PR 등)에서는 리포트만 건너뛴다. 테스트 실패는 이미 job 결과로 드러난다
        print("::warning::NOTION_TOKEN이 없어 Notion Defect 등록을 건너뜁니다.")
        return 0

    duplicate = existing_open_defect(args.sha)
    if duplicate:
        print(f"같은 커밋의 처리 중 Defect가 이미 있어 새로 만들지 않습니다: {duplicate}")
        return 0

    page = notion("POST", "/pages", {"parent": {"database_id": DEFECT_DB}, "properties": properties})
    print(f"Notion Defect 등록: {page['url']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
