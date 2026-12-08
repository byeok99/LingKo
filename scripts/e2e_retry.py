#!/usr/bin/env python3
"""야간 회귀 E2E의 "실패한 TC만 1회 재시도"를 돕는다.

CI 러너가 느려 일시적으로 실패하는 테스트가 섞이므로, 첫 실행에서 실패한 TC(@Nested 클래스)만 다시 돌리고
그래도 실패한 것만 결함 후보로 남긴다. 두 명령을 제공한다.

- failed-classes: JUnit XML(build/test-results/test)에서 실패·오류가 난 테스트 클래스 이름을 한 줄씩 출력한다.
  Notion TC 하나가 @Nested 클래스 하나라서, 클래스 단위로 다시 돌리면 TC의 사전조건 hook까지 함께 돈다.
- merge: 첫 실행 결과(jsonl)에 재시도 결과를 덮어써 최종 결과 jsonl을 만든다. 재시도로 통과한 테스트는
  SUCCESSFUL로 두고 메시지에 "재시도 후 통과"와 첫 실패 원인을 남겨 불안정한 테스트를 따로 찾을 수 있게 한다.

결과 jsonl 형식은 e2e TcResultListener가 쓰는 한 줄 JSON(tcId, path, status, durationMs, message)이다.
"""
import argparse
import glob
import json
import os
import sys
import xml.etree.ElementTree as ET

# 첫 실행에서 이 상태면 재시도 대상이다. ABORTED는 가정(사전조건) 불충족이라 환경 문제일 수 있어 함께 재시도한다
RETRY_STATUSES = {"FAILED", "ABORTED"}
RETRIED_PASS_NOTE = "재시도 후 통과"


def failed_classes(results_dir):
    """JUnit XML에서 실패·오류가 있는 testcase의 classname을 처음 나온 순서대로 돌려준다."""
    classes = []
    for path in sorted(glob.glob(os.path.join(results_dir, "TEST-*.xml"))):
        for case in ET.parse(path).getroot().iter("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                name = case.get("classname", "")
                if name and name not in classes:
                    classes.append(name)
    return classes


def load(path):
    if not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as file:
        return [json.loads(line) for line in file if line.strip()]


def merge(first, retry):
    """첫 실행 순서를 유지하고, 재시도 대상이었던 테스트만 재시도 결과로 바꾼다."""
    retried = {row["path"]: row for row in retry}
    merged = []
    for row in first:
        again = retried.get(row["path"])
        if row["status"] not in RETRY_STATUSES or again is None:
            merged.append(row)
            continue
        if again["status"] == "SUCCESSFUL":
            first_failure = row.get("message", "")
            merged.append({**again, "message": f"{RETRIED_PASS_NOTE} (첫 실패: {first_failure})"})
        else:
            merged.append(again)
    return merged


def main():
    parser = argparse.ArgumentParser(description="야간 회귀 E2E 실패 TC 1회 재시도 도우미")
    commands = parser.add_subparsers(dest="command", required=True)
    listing = commands.add_parser("failed-classes")
    listing.add_argument("--results-dir", default="e2e/build/test-results/test")
    merging = commands.add_parser("merge")
    merging.add_argument("--first", required=True)
    merging.add_argument("--retry", required=True)
    merging.add_argument("--out", required=True)
    args = parser.parse_args()

    if args.command == "failed-classes":
        for name in failed_classes(args.results_dir):
            print(name)
        return 0

    merged = merge(load(args.first), load(args.retry))
    with open(args.out, "w", encoding="utf-8") as file:
        for row in merged:
            file.write(json.dumps(row, ensure_ascii=False) + "\n")
    remaining = [row["path"] for row in merged if row["status"] in RETRY_STATUSES]
    retried_pass = [row["path"] for row in merged if row.get("message", "").startswith(RETRIED_PASS_NOTE)]
    print(f"최종 {len(merged)}건: 재시도 후 통과 {len(retried_pass)}건, 재시도 후에도 실패 {len(remaining)}건")
    for path in remaining:
        print(f"  실패: {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
