#!/usr/bin/env bash
set -euo pipefail

root_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)

# macOS 기본 bash 3.2는 set -e에서도 실패한 [[ ]]로 멈추지 않으므로 조건 검사는 이 함수로 실패시킨다.
require() {
  "$@" || { echo "FAIL: $*" >&2; exit 1; }
}

python3 -m json.tool "$root_dir/backend/aws/cloudwatch-agent.json" >/dev/null
python3 -m json.tool "$root_dir/backend/aws/cloudwatch-dashboard.json.template" >/dev/null
python3 -m json.tool "$root_dir/backend/aws/s3-instance-role-policy.json.template" >/dev/null
bash -n "$root_dir/scripts/apply-cloudwatch-observability.sh"
bash -n "$root_dir/scripts/apply-ec2-s3-policy.sh"
require test -x "$root_dir/scripts/verify-s3-instance-role.sh"
bash -n "$root_dir/scripts/verify-s3-instance-role.sh"

grep -Fq '"statsd"' "$root_dir/backend/aws/cloudwatch-agent.json"
grep -Fq '"metric_separator": "_"' "$root_dir/backend/aws/cloudwatch-agent.json"
if grep -Eq '"(parse_data_dog_tags|percentiles)"' "$root_dir/backend/aws/cloudwatch-agent.json"; then
  echo 'CloudWatch Agent JSON contains unsupported StatsD properties' >&2
  exit 1
fi
grep -Fq 'DefaultCredentialsProvider.create()' "$root_dir/backend/src/main/java/com/lingko/lingko/core/config/S3Config.java"
for prefix in evaluation-audio guide-segments images videos; do
  grep -Fq "__BUCKET_ARN__/$prefix/*" "$root_dir/backend/aws/s3-instance-role-policy.json.template"
done

# CloudWatch Agent의 기본 metric_separator는 점을 밑줄로 변환한다. Dashboard와 Alarm이
# Micrometer 원본 이름을 조회하면 운영 지표가 있어도 빈 결과가 되므로 실제 export 이름을 고정한다.
dashboard="$root_dir/backend/aws/cloudwatch-dashboard.json.template"
for metric_name in \
  lingko_evaluation_worker_heartbeat_age_seconds \
  lingko_evaluation_oldest_pending_age_seconds \
  lingko_evaluation_executions; do
  grep -Fq "$metric_name" "$dashboard"
done
# custom metric 무료 한도(10개): Dashboard는 export하는 지표만 직접 지정하고, 볼 때마다 과금되는 SEARCH 식을 쓰지 않는다.
if grep -Eq 'SEARCH|jvm_|http_server_|hikaricp_|percentile' "$dashboard"; then
  echo 'Dashboard references metrics outside the free-tier export set' >&2
  exit 1
fi
grep -Fq -- '--metric-name lingko_evaluation_worker_heartbeat_age_seconds' \
  "$root_dir/scripts/apply-cloudwatch-observability.sh"
grep -Fq -- '--metric-name lingko_evaluation_oldest_pending_age_seconds' \
  "$root_dir/scripts/apply-cloudwatch-observability.sh"
grep -Fq -- '--metric-name lingko_evaluation_executions' \
  "$root_dir/scripts/apply-cloudwatch-observability.sh"
# gauge 사전 확인 2곳 + gauge Alarm 2개, counter Alarm 1개.
# Micrometer datadog flavor가 붙이는 statistic tag가 빠지면 Alarm이 데이터를 찾지 못한다(2026-12-02 운영 확인).
apply_script="$root_dir/scripts/apply-cloudwatch-observability.sh"
require test "$(grep -Fc 'Name=metric_type,Value=gauge Name=statistic,Value=value' "$apply_script")" -eq 4
require test "$(grep -Fc 'Name=metric_type,Value=counter Name=statistic,Value=count' "$apply_script")" -eq 1
require test "$(grep -Fc 'Name=metric_type' "$apply_script")" -eq 5
# 두 gauge가 한 위젯 줄에 있으므로 줄 수가 아니라 등장 횟수를 센다.
require test "$(grep -Fo '"metric_type","gauge","statistic","value"' "$dashboard" | wc -l)" -eq 2
require test "$(grep -Fc '"metric_type","counter","statistic","count"' "$dashboard")" -eq 1
# 사전 확인은 dimension 부분 일치가 아니라 개수까지 같은 시계열만 인정해야 한다.
grep -Fq 'length(Dimensions) ==' "$apply_script"
if grep -Fq 'jvm_memory_used' "$root_dir/scripts/apply-cloudwatch-observability.sh"; then
  echo 'apply script requires a metric that is no longer exported' >&2
  exit 1
fi

# 컨테이너는 IMDSv2만 사용하며 host의 metadata hop limit 2 설정을 적용 script가 보장한다.
prod_compose="$root_dir/backend/docker-compose.prod.yml"
require test "$(grep -Fc 'AWS_EC2_METADATA_V1_DISABLED: "true"' "$prod_compose")" -eq 3
# StatsD는 Alarm 지표를 가진 evaluation-worker만 보낸다. API까지 켜면 HTTP·JVM 지표로 무료 한도를 넘는다.
require test "$(grep -Fc 'MANAGEMENT_STATSD_METRICS_EXPORT_ENABLED: "true"' "$prod_compose")" -eq 1
grep -Fq 'modify-instance-metadata-options' "$root_dir/scripts/apply-ec2-s3-policy.sh"
grep -Fq -- '--http-tokens required' "$root_dir/scripts/apply-ec2-s3-policy.sh"
grep -Fq -- '--http-put-response-hop-limit 2' "$root_dir/scripts/apply-ec2-s3-policy.sh"
grep -Fq 's3ExternalIntegrationTest' "$root_dir/scripts/verify-s3-instance-role.sh"
grep -Fq 'AWS_EC2_METADATA_V1_DISABLED=true' "$root_dir/scripts/verify-s3-instance-role.sh"

# rg가 없는 환경에서 검사가 조용히 건너뛰어지지 않도록 기본 grep을 쓴다.
if grep -rnE 'AWS_ACCESS_KEY|AWS_SECRET_KEY|StaticCredentialsProvider|AwsBasicCredentials' \
  "$root_dir/backend/src/main" "$root_dir/backend/.env.example" "$root_dir/backend/build.gradle"; then
  echo 'Long-lived AWS credential dependency remains' >&2
  exit 1
fi

DB_PASSWORD=test docker compose \
  -f "$root_dir/backend/docker-compose.yml" \
  -f "$root_dir/backend/docker-compose.prod.yml" config --quiet

echo 'observability configuration test: PASS'
