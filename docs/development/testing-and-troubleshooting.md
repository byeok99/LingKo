# 테스트 구성과 재현 범위

## 기본 검증

백엔드 디렉터리:

```bash
./gradlew compileJava
./gradlew test
./gradlew integrationTest
```

앱 디렉터리:

```bash
flutter analyze
flutter test
```

명령 목록은 실행 결과가 아닙니다. 변경마다 실제 수행한 범위와 결과를 구분합니다.

## Backend CI

`develop` 대상 Pull Request를 열거나 새 commit을 push하면 GitHub Actions의 `Backend CI`가 실행됩니다. Java 21 환경에서 단위 test, 통합 test, 합산 line coverage 80% 기준과 `bootJar` 생성을 순서대로 검증합니다.

CI 성공은 운영 배포를 의미하지 않습니다. 현재 workflow는 검증만 수행하며, 외부 서비스 자격증명과 비용이 필요한 `externalIntegrationTest`는 실행하지 않습니다. `Backend test`는 `develop` ruleset의 required status check입니다.

## Flutter CI

`develop` 대상 Pull Request에는 `Flutter CI`도 실행됩니다. 프로젝트 생성 환경과 같은 Flutter 3.29.1을 설치하고 `pubspec.lock`을 강제한 의존성 설치, 정적 분석, 전체 test와 line coverage 80% 기준을 검증합니다.

이 workflow는 Linux에서 실행하는 Dart·Flutter test gate입니다. iOS 서명 build, App Store 배포, 실제 기기 권한과 외부 API 연결은 검증하지 않습니다. `Flutter test`는 `develop` ruleset의 required status check입니다.

## Docker CI

`develop` 대상 Pull Request에는 `Docker CI`도 실행됩니다. placeholder DB 비밀번호와 추적된 `.env.example`로 Compose 설정을 검증하고, Backend Dockerfile로 Registry에 push하지 않는 임시 이미지를 빌드합니다. API, evaluation worker와 guide prewarm은 같은 Dockerfile을 사용하므로 한 번의 image build로 공통 runtime을 검증합니다.

빌드가 끝나면 image 안의 Spring Boot JAR, Java와 FFmpeg 실행 가능 여부를 확인합니다. 이 검증은 컨테이너 기동, MySQL 연결, 운영 Secret, Registry 업로드와 EC2 배포를 포함하지 않습니다. `Docker build`는 `develop` ruleset의 required status check입니다.

## E2E smoke CI

`.github/workflows/e2e-smoke.yml`(job 이름 `E2E smoke`)은 `develop`으로 가는 모든 PR(과 수동 실행)에서 핵심 흐름 스모크(`EvaluationSmokeTest`, `@Tag("smoke")`)를 돌립니다. 흐름은 홈 → 추천 문장 선택 → 녹음 → 제출 → 평가 대기(`Scoring`) → 결과 점수 → 평가 기회 1회 차감(화면·서버) → 기록 탭 새 기록입니다.

- GitHub 호스팅 macOS runner(`macos-15`)에서 MySQL 8.0(Homebrew), Backend(`local,e2e`, `bootJar`), iOS 시뮬레이터, E2E 앱 빌드, Appium을 차례로 띄우고 `cd e2e && ./gradlew smokeTest`를 실행합니다. 첫 세션에서 WebDriverAgent를 빌드하므로 `-Dappium.wdaLaunchTimeoutMs=600000`을 줍니다. 이 준비 단계는 공용 composite action `.github/actions/e2e-environment`에 있고 야간 회귀와 함께 씁니다.
- 외부 서비스 없이 돌도록 Backend는 e2e 프로필 가짜 구현(로컬 음성 저장소·고정 점수 평가기·영상 없음, 「E2E 테스트 세션」 절)을, 앱은 E2E 빌드의 가짜 녹음기(`lib/e2e/fake_audio_recorder_service.dart`, 코드로 만든 16kHz mono WAV)를 씁니다. 그래서 화면·API·서버 상태 전이는 운영 코드 그대로 검증하고, 마이크·Azure·S3·Replicate 연동 자체는 검증하지 않습니다.
- 필수 체크이므로 경로 필터를 두지 않습니다. 실패하면 Backend·Appium 로그와 테스트 리포트가 `e2e-smoke-logs` artifact로 7일간 남습니다.
- 느린 runner 대응: 3코어 macOS runner에서 시뮬레이터·debug 앱·WebDriverAgent가 CPU를 나눠 쓰면, 평소 0.1초 안팎인 API가 앱 시작 직후 서버 안에서만 12초까지 걸립니다. 앱 기본 API timeout(8초)을 넘기면 동의 확인 실패로 fail-closed 동의 화면에 머물거나 홈 추천 문장 실패 카드가 떠 스모크가 실패했습니다. 그래서 CI의 E2E 앱 빌드만 `--dart-define=LINGKO_API_TIMEOUT_SECONDS=30`으로 timeout을 늘립니다(운영·일반 빌드는 8초 그대로, `defaultApiTimeout`). 그래도 홈 추천 문장 실패 카드가 뜨면 `HomePage.waitUntilLoaded()`가 사용자처럼 `Retry`를 최대 2번 누르고 그 사실을 테스트 출력에 남깁니다. 서버가 실제로 실패하면 다시 눌러도 실패하므로 회귀는 드러나지만, "응답이 8초를 넘는" 성능 회귀는 스모크로 잡지 않습니다. 앱 실행 직후 홈이 처음 그려질 때까지는 CI에서 `-De2e.homeLoadTimeoutSec=90`으로 90초까지 기다립니다(로컬 기본 30초). 동의 상태 조회가 서버 안에서만 22초 걸린 실행이 있었기 때문입니다.
- 실패 증거: 테스트가 실패하면 그 순간의 스크린샷과 화면 구조(page source)를 `e2e/build/failure-artifacts/`에 남기고 artifact에 포함합니다(`BaseTest`).
- 병합 뒤(`develop` push)에는 돌리지 않고 Notion Defect도 올리지 않습니다. 필수 체크가 최신 `develop` 반영을 요구하므로 PR에서 검증한 코드와 병합 결과가 같고, 실제로 병합 뒤 실패는 모두 불안정한 테스트·runner 환경이었습니다(자동 등록 Defect는 `Rejected`). PR 실패는 작성자가 병합 전에 고치므로 PR 화면의 체크 결과로 충분합니다. `develop` 확인과 Defect 등록은 「야간 회귀」가 맡습니다.
- 로컬에서 같은 검사: `cd e2e && ./gradlew smokeTest`(Backend는 API 프로세스에 worker를 켠 `local,e2e`, 앱은 E2E 빌드).

## 야간 회귀

`.github/workflows/nightly-regression.yml`은 매일 KST 03:17(UTC 18:17)에 develop 최신 커밋으로 전체 회귀를 돌립니다. Actions 화면의 `Run workflow`로 수동 실행할 수도 있습니다. PR 필수 체크가 아니므로 병합을 막지 않습니다.

| job | 내용 |
|---|---|
| `Nightly backend` | `./gradlew test integrationTest` (ubuntu) |
| `Nightly Flutter` | `flutter analyze`, `flutter test` (ubuntu) |
| `Nightly E2E` | E2E 전체 `./gradlew test` (macos-15, E2E smoke와 같은 `e2e-environment`) |

- 운영 서버를 쓰지 않습니다. E2E는 runner 안의 MySQL·Backend(e2e 프로필 가짜 외부 서비스)·시뮬레이터로 돌기 때문에 사용자 트래픽 시간대와 관계없습니다. 정각은 GitHub 예약이 몰려 늦어지기 쉬워 피했습니다.
- `externalIntegrationTest`는 실제 Azure·S3 자격 증명이 필요해 넣지 않습니다.
- **실패 TC 1회 재시도:** CI runner가 느려 일시적으로 실패하는 테스트가 섞이므로, 첫 실행에서 실패한 TC(@Nested 클래스)만 한 번 다시 돌립니다(`scripts/e2e_retry.py`). 재시도로 통과한 테스트는 통과로 보되 결과 메시지에 "재시도 후 통과 (첫 실패: …)"를 남깁니다.
- **Notion 기록:** 결과가 있으면 성공·실패와 관계없이 Test Cycle 1행(실행 이유 `전체 회귀`, Run ID `YYYY-MM-DD-HHMM-nightly`)과 TC별 Test Run을 남깁니다. 재시도 후 통과한 TC는 Test Run의 Actual Result에 그 메시지가 남아 불안정한 TC를 찾을 수 있습니다.
- **Defect:** 재시도 후에도 실패한 테스트가 있으면 `scripts/e2e_failure_to_notion.py`가 Notion QA `Defect` DB에 1건(제목 머리표 `[E2E nightly]`, 상태 `Open`, 발견 경로 `자동화 실행`, 재현 절차·기대/실제 결과·환경, 증거 자료는 실행 링크)을 올립니다. Defect 자동 등록은 이 경로 하나뿐입니다. 같은 커밋의 처리 중 Defect가 있으면 새로 만들지 않습니다. 준비 단계 실패(결과 파일 없음)는 Defect를 만들지 않고 job 실패로만 드러납니다. 원인은 비워 두므로 분석 결과 CI 환경 문제·flaky면 상태를 `Rejected`로 바꿉니다. 스크립트는 DB 속성 이름(`PROP`)으로 값을 넣으므로, Notion에서 속성 이름을 바꾸면 스크립트도 같이 바꿉니다. 이름이 어긋나면 등록하지 않고 빠진 이름을 실행 요약에 오류(`::error::`)로 남깁니다. 저장소 secret `NOTION_TOKEN`이 필요하며, 없으면 경고만 남기고 건너뜁니다. 리포트 단계 실패는 CI 결과를 바꾸지 않습니다. 회귀 확인: `./scripts/tests/e2e-failure-to-notion-test.sh`
- 로그·결과(jsonl, JUnit XML, 실패 스크린샷)는 `nightly-e2e-results` artifact로 14일 보관합니다.
- 회귀 확인: `./scripts/tests/e2e-retry-test.sh`

## develop 병합 보호

`protect-develop` ruleset은 `develop` 변경에 Pull Request를 요구하고 `Backend test`, `Flutter test`, `Docker build`, `E2E smoke`가 모두 성공해야 병합을 허용합니다. 네 이름은 GitHub required status check가 workflow가 아닌 job 이름을 사용한다는 계약에 맞춰 고유하게 유지합니다.

필수 check는 최신 `develop` 기준으로 다시 검증하며 GitHub Actions가 생성한 결과만 인정합니다. ruleset에는 bypass 사용자를 두지 않고 branch 삭제와 force push를 차단합니다. 개인 프로젝트이므로 다른 사용자의 승인은 요구하지 않지만, 작성자 자신도 PR과 CI 검증은 우회할 수 없습니다. 병합 이후 수동으로 실행하는 `Backend CD`는 required check에 포함하지 않습니다.

Required check 이름 회귀 검증:

```bash
./scripts/tests/ci-required-checks-test.sh
```

## Backend CD

`develop` 병합은 운영 배포를 자동 실행하지 않습니다. 배포할 commit을 CI에서 검증하고 `Actions` → `Backend CD` → `Run workflow`에서 `develop`을 선택한 뒤 운영 배포 확인 항목을 체크해야 `production` Environment 배포가 시작됩니다. 이는 배포 가능한 상태를 계속 유지하되 운영 반영은 사람이 결정하는 Continuous Delivery 정책입니다.

Environment의 deployment branch policy는 `develop`만 허용합니다. workflow도 선택한 ref가 `develop`인지, 명시적 승인 입력이 `true`인지 다시 검사합니다. 동시 배포는 하나로 제한하며 진행 중인 배포를 새 실행이 취소하지 않습니다.

GitHub Actions는 장기 AWS Access Key를 저장하지 않습니다. `id-token: write`로 발급받은 OIDC token을 AWS STS의 단기 자격 증명으로 교환하며, AWS role의 신뢰 조건은 `repo:byeok99/LingKo:environment:production`으로 제한합니다. Environment에는 다음 비밀값이 아닌 설정값이 필요합니다.

- `AWS_REGION`: 현재 운영 리전
- `AWS_DEPLOY_ROLE_ARN`: GitHub OIDC가 assume할 최소 권한 role
- `AWS_EC2_INSTANCE_ID`: SSM managed node로 등록된 배포 대상 하나

배포 role은 대상 instance와 AWS 관리 문서 `AWS-RunShellScript`에 대한 `ssm:SendCommand`, 대상의 Online 여부와 실행 결과를 확인할 최소 조회 권한만 가집니다. 애플리케이션 S3 key나 EC2 instance role을 GitHub에 공유하지 않습니다.

EC2 명령은 원격 `develop`이 workflow의 정확한 commit인지, 서버의 추적 파일이 깨끗한지 확인하고 fast-forward만 허용합니다. 이후 commit SHA로 공용 Backend image를 한 번 빌드해 API와 evaluation worker를 함께 교체합니다. DB indicator를 포함한 `/actuator/health` 응답, 두 container의 실행 상태와 `RestartCount=0`을 확인하고 15초 안정화 뒤 같은 계약을 다시 통과해야 성공합니다. 이중 확인은 restart policy가 시작 직후의 crash를 잠시 `Running`으로 보이게 하는 구간을 정상 배포로 오인하지 않기 위한 것입니다.

교체 전 image는 `rollback-<UTC 시각>` tag로 보존합니다. 새 image의 명령 실행 또는 health check가 실패하면 API와 Worker를 직전 image로 되돌리고 workflow를 실패 처리합니다. 이 rollback은 database migration이나 서버 Git checkout을 되돌리지 않으므로, Flyway migration은 항상 이전 애플리케이션과 호환되는 순방향 변경이어야 합니다.

배포 스크립트 회귀 검증:

```bash
./scripts/tests/deploy-backend-test.sh
```

이 테스트는 AWS나 운영 Docker를 호출하지 않고 mock command로 잘못된 SHA·dirty checkout 차단, 정확한 image tag 배포, health check 실패와 container 재시작의 rollback, 안정화 전후 재확인, 배포 성공 후에만 하는 이전 image·build cache 정리(현재·rollback image 보존, 정리 실패 시에도 배포 성공 유지)를 검증합니다. 실제 OIDC·SSM·운영 네트워크는 production 실행에서 별도로 검증합니다.

## CloudWatch 애플리케이션 로그

Spring Boot는 별도 파일을 만들지 않고 stdout으로만 기록합니다. 기본 `docker-compose.yml`은 로컬 개발이 AWS 자격 증명을 요구하거나 운영 로그와 섞이지 않도록 모든 서비스에 회전되는 `json-file`을 사용합니다. 운영 배포 스크립트만 `docker-compose.prod.yml`을 함께 합성해 API stdout을 `/lingko/prod/api`, 평가 Worker stdout을 `/lingko/prod/worker` Log Group으로 전송합니다. Docker가 각 container ID를 stream 이름으로 사용하므로 재배포된 container가 기존 stream을 공유하지 않습니다. 두 Group은 `us-east-1`에서 14일 보관하며 기본 애플리케이션 로그 레벨은 `INFO`입니다.

운영 API·Worker의 `awslogs`는 `mode=non-blocking`, `max-buffer-size=4m`으로 설정해 CloudWatch 전송 지연이 애플리케이션 실행을 직접 막지 않게 합니다. 이 모드는 buffer가 가득 차면 일부 로그를 버릴 수 있으므로 장애 시 애플리케이션 오류와 함께 Docker daemon 로그도 확인해야 합니다. 운영 MySQL과 수동 `guide-prewarm`, 로컬의 모든 서비스는 CloudWatch로 보내지 않고 `json-file`을 파일당 10 MiB, 최대 3개로 회전합니다.

운영 `.env`에서 목적지를 바꿔야 할 때만 다음 비밀값이 아닌 설정을 사용합니다.

- `AWS_LOGS_REGION` (기본 `us-east-1`)
- `AWS_LOGS_API_GROUP` (기본 `/lingko/prod/api`)
- `AWS_LOGS_WORKER_GROUP` (기본 `/lingko/prod/worker`)

배포 스크립트는 새 image를 만든 뒤 API와 Worker의 각 Log Group에 일회성 canary container를 실행합니다. Docker logging driver 초기화에 실패하면 실행 중인 container를 교체하기 전에 배포를 중단합니다. Log Group은 자동 생성하지 않으므로 미리 만들고 EC2 Instance Role에 `logs:CreateLogStream`과 `logs:PutLogEvents` 권한을 부여해야 합니다.

로컬 설정 회귀 검증:

```bash
./scripts/tests/cloudwatch-logs-test.sh
./scripts/tests/deploy-backend-test.sh
```

배포 후 CloudWatch Console에서 region을 `us-east-1`로 선택하고 `Logs` → `Log groups`에서 두 Group의 최신 stream을 각각 확인합니다. EC2에서는 driver와 Spring 파일 로그 제거 상태를 다음처럼 확인합니다.

```bash
docker inspect lingko-backend --format '{{.HostConfig.LogConfig.Type}}'
worker_id=$(docker compose -f /home/ubuntu/LingKo/backend/docker-compose.yml ps -q evaluation-worker)
docker inspect "$worker_id" --format '{{.HostConfig.LogConfig.Type}}'
docker exec lingko-backend sh -c 'test ! -e /app/logs/lingko.log'
```

인증 Header·token·Presigned URL·사용자 문장·음성·이메일·소셜 ID와 사용자별 S3 object key는 기록하지 않습니다. 내부 작업 ID는 장애 추적에 필요한 범위에서만 사용하며, 예측하지 못한 500은 응답에 예외 메시지를 노출하지 않고 서버에서 `ERROR`로 기록합니다.

### 요청 단위 로그 추적

API는 모든 HTTP 요청에 `X-Request-Id` 응답 Header를 반환하고 같은 값을 MDC `requestId`와 오류 응답
본문에 사용합니다. 외부 Header는 영숫자로 시작하고 영숫자·점·밑줄·하이픈만 포함한 1~64자일 때만
수용하며, 나머지는 서버 UUID로 교체해 로그 주입을 막습니다. 요청 완료 INFO 로그에는 method, status,
outcome, duration만 기록하고 URL·query·본문은 기록하지 않습니다. Servlet thread 재사용으로 다른 요청의
ID가 섞이지 않도록 요청 종료 시 MDC 값을 제거합니다.

console 로그는 `requestId=<값>`을 포함합니다. HTTP 요청을 처리하지 않는 평가 Worker는
`requestId=none`이며, 비동기 작업 로그의 `jobId=<값>`으로 한 작업을 추적합니다. CloudWatch Logs
Insights에서는 사용자로부터 받은 ID를 그대로 query 문법에 붙이지 말고 허용 형식을 확인한 뒤 다음처럼
검색합니다.

```text
fields @timestamp, @message
| filter @message like /requestId=5b8df634-fbab-44d2-9a89-8e1698570dc2/
| sort @timestamp asc
```

Worker 작업은 `/lingko/prod/worker`에서 `jobId=<작업 ID>`로 같은 방식으로 검색합니다. `requestId`와
`jobId`는 로그 검색용이며 CloudWatch Metric dimension으로 사용하지 않습니다.

## CloudWatch Agent OS 지표

운영 EC2는 Instance Profile `LingKoEc2SsmRole`의 임시 자격 증명으로 CloudWatch에 지표를 전송합니다. 장기 AWS Access Key를 Agent 설정에 저장하지 않습니다. 저장소의 `backend/aws/cloudwatch-agent.json`은 60초 간격으로 `CWAgent` namespace에 OS 지표와 Worker의 StatsD allowlist 지표를 전송합니다. custom metric 무료 한도(10개) 안에 두기 위해 OS 지표는 Alarm이 쓰는 두 개만 수집합니다.

- `mem_used_percent`
- 루트(`/`)의 `disk_used_percent`

모든 지표에는 `InstanceId`를 붙이고 `drop_device`로 재부팅 시 달라질 수 있는 device dimension을 제거합니다. Docker overlay와 메모리 filesystem은 수집하지 않습니다. Spring 지표에는 `environment`, `service`와 bounded outcome/provider tag만 추가합니다. 세부 지표·Alarm·비용·디스크 대응은 [운영 모니터링·장애 대응](../operations/monitoring-and-incident-response.md)을 참고합니다.

운영 적용은 `develop` 병합 후 `Actions` → `CloudWatch Agent` → `Run workflow`에서 `develop`을 선택하고 확인 항목을 체크해 시작합니다. 이 workflow는 Backend CD와 같은 production Environment·OIDC·SSM 경로를 사용하며, 정확한 `develop` commit만 EC2에 fast-forward한 뒤 설치합니다. 병합만으로 자동 실행되지는 않습니다.

EC2에서 직접 복구해야 할 때만 저장소의 최신 `develop`을 받은 뒤 다음 명령을 사용합니다.

```bash
cd /home/ubuntu/LingKo
sudo ./scripts/install-cloudwatch-agent.sh
```

설치 스크립트는 Ubuntu `amd64`·`arm64`만 허용하며 AWS 공식 GPG key fingerprint와 package signature를 검증한 후 설치합니다. 설정 schema 검증, service 시작, 부팅 시 자동 시작까지 한 번에 수행합니다. workflow는 설치 후 service를 한 번 더 재시작하고 active·enabled 상태와 최근 journal을 SSM 결과로 확인합니다.

로컬 회귀 검증:

```bash
./scripts/tests/cloudwatch-agent-test.sh
```

적용 후에는 service와 Agent 로그를 확인합니다.

```bash
sudo /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a status
sudo systemctl is-enabled amazon-cloudwatch-agent.service
sudo journalctl -u amazon-cloudwatch-agent --since '10 minutes ago' --no-pager
```

CloudWatch Console의 `Metrics` → `CWAgent`에서 현재 `InstanceId`의 OS 지표와 `service=worker` 애플리케이션 지표가 5분 이상 연속 수집되는지 확인합니다. 중단해야 하면 먼저 Agent를 멈추고, 다시 적용할 때 동일 설치 스크립트를 실행합니다.

```bash
sudo /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a stop
```

## 테스트 경계

- 단위 테스트: 입력 검증, 변환 규칙, 응답 파싱과 서비스 상태 전이
- Spring/JPA 테스트: 작업 생성의 멱등성, 쿼터 경쟁, 결과 저장과 상태 전이
- Flutter 테스트: 화면 동작, API 계약, 세션과 폴링 처리
- 외부 통합 테스트: 실제 외부 서비스와의 연결. 별도 `externalIntegrationTest` 작업을 사용하며 자격증명과 비용을 확인한 뒤 실행합니다.

H2와 외부 서비스 대역을 사용하는 테스트는 MySQL의 실제 잠금·실행 계획이나 Azure·S3 응답시간을 검증한 것으로 해석하지 않습니다. JaCoCo 보고서가 존재하는 것과 커버리지 임계값을 강제하는 것은 별개입니다.

### E2E 테스트 세션

E2E 테스트는 소셜 로그인 화면 대신 `e2e` 프로필 전용 `POST /test-support/sessions`로 세션을 받습니다. 응답은 실제 로그인과 같은 `AuthTokenResponse`입니다.

- 기본(`consented=true`): 고정 테스트 사용자를 재사용하고 약관·AI 처리 동의를 기록합니다.
- `consented=false`: 동의 화면 흐름을 시험하도록 동의 기록 없는 새 사용자를 매번 만듭니다.
- `PUT /test-support/quota?remaining=<0~5>`: 고정 테스트 사용자의 평가 기회를 지정한 값으로 맞추고 `GET /api/quota/today`와 같은 응답을 돌려줍니다. 5회 미만이면 다음 충전 시각은 지금부터 1시간 뒤이고 5회면 `null`입니다. 광고 보상 기회는 0으로 둡니다. 기존 quota 행을 새로 만들기 때문에 진행 중 평가의 예약도 사라집니다. 평가가 진행 중이지 않을 때만 호출하세요. 세션을 한 번도 발급하지 않았으면 409입니다(404는 `e2e` 프로필이 꺼져 있다는 뜻).
- `PUT /test-support/quota/next-refill?secondsFromNow=<-3599~3600>`: 남은 기회는 그대로 두고 다음 자연 충전 시각만 지금부터 지정한 초 뒤로 옮긴 다음, 충전이 반영된 `GET /api/quota/today`와 같은 응답을 돌려줍니다. 음수면 이미 지난 시각이라 운영과 같은 충전 규칙으로 바로 1회 충전됩니다. 하한이 -3599초인 이유는 한 번 호출에 충전이 1회만 일어나게 하기 위해서입니다. 5회 보유처럼 충전 대기가 없거나 세션을 발급한 적이 없으면 409입니다. `quota`와 같은 이유로 진행 중 평가의 예약이 사라집니다.
- `DELETE /test-support/evaluations`: 고정 테스트 사용자의 연습 기록(평가 결과와 단어·음절 행)을 모두 지우고 지운 수를 돌려줍니다. 평가 기회와 평가 작업은 그대로입니다.
- `POST /test-support/evaluations`: "평가가 이미 끝난" 연습 기록을 넣습니다. 로컬은 S3·Azure가 없어 실제 평가로 기록을 만들 수 없기 때문에, 기록을 읽는 화면(기록 탭·상세·취약 음절·그래프)을 검증하는 용도입니다. 업로드·평가 작업·평가 기회 차감은 거치지 않으므로 평가 자체는 검증하지 않습니다. 저장은 운영 평가 완료와 같은 `EvaluationPersistenceService.saveResult`를 써서 단어 점수 저장 규칙이 그대로 적용됩니다.
  - 본문: `{"records":[{"sentenceId":6 | "text":"음악을 들어요", "standardPronunciation":null, "score":75, "accuracy":80, "fluency":70, "completeness":90, "wordScores":[85, null]}]}`. `records`는 오래된 것부터 최신 순이며, 생성 시각은 마지막 기록을 지금으로 두고 1분씩 이르게 맞춥니다.
  - `sentenceId`가 있으면 추천 문장 기록, 없으면 `text`의 자유 문장 기록입니다. `standardPronunciation`이 `null`이면 현재 규칙으로 계산하고, 값을 주면 과거 snapshot처럼 그대로 저장합니다.
  - `wordScores`는 표준 발음을 공백으로 나눈 어절마다의 점수이며 개수가 같아야 합니다(다르면 400). 하나라도 `null`이면 단어 점수를 신뢰할 수 없는 결과로 저장되어 화면에 '—'로 보입니다.
  - 기존 기록은 지우지 않으므로 정확한 상태가 필요하면 먼저 `DELETE`를 호출하세요. 세션을 발급한 적이 없으면 409입니다.

`e2e` 프로필은 평가 흐름 전체(업로드 → 작업 생성 → worker 평가 → 결과 → 기회 차감 → 기록)를 외부 서비스 없이 돌리도록 외부 연동을 가짜 구현으로 바꿉니다(`@Primary`). 실제 S3·Azure·Replicate 연동은 검증하지 않습니다.

| 운영 | e2e 프로필 | 동작 |
|---|---|---|
| S3 (`S3EvaluationAudioStorage`) | `E2eLocalEvaluationAudioStorage` | 업로드 티켓의 `uploadUrl`이 `PUT /test-support/uploads?key=...`(인증 없음)를 가리키고, 음성을 `e2e.audio-dir`(기본 `${java.io.tmpdir}/lingko-e2e-audio`)에 둡니다. WAV·크기·사용자 prefix 검증은 운영과 같습니다. |
| Azure (`AzureSpeechEvaluator`) | `E2eFixedSpeechEvaluator` | 지연 시간(기본 `e2e.fake-evaluation.delay-ms`=2000ms) 뒤 종합 85·Accuracy 84·Fluency 80·Completeness 90, 표준 발음 어절마다 82점을 돌려줍니다. 평가 전 WAV header 검증은 그대로 거칩니다. 실패를 켜면 매 시도가 일시 장애로 실패해 재시도를 모두 소진하고 최종 실패(기회 복구)합니다. |
| Replicate (`FrameInterpolationVideoGenerator`) | `E2eNoVideoGenerator` | 기본은 영상을 만들지 않고 정적 첫 프레임으로 강등합니다. 영상을 켜면 입 모양이 바뀌는 음절에 샘플 영상 `GET /test-support/guide-video.mp4`(Range 지원) URL을 돌려줍니다. URL 호스트는 `e2e.public-base-url`(기본 `http://127.0.0.1:8080`)입니다. 생성 URL은 운영처럼 음절에 저장돼 다음 평가에서 재사용되므로, 영상 없음을 확인하는 TC는 영상을 켠 적 없는 음절을 씁니다. |

테스트는 `PUT /test-support/fake-evaluation`으로 가짜 평가 동작을 실행 중에 바꾸고, 끝나면 `DELETE /test-support/fake-evaluation`으로 기본값을 되돌립니다(`E2eFakeEvaluationControl`, 프로세스 메모리).

- 파라미터(모두 선택, 넘긴 항목만 변경): `delayMs`(0 이상, 음수 400), `failing`(평가기 실패), `holdDownload`(worker가 평가 시작 전 음성 내려받기에서 대기. 이 사이 AI 동의를 철회하면 worker의 동의 재확인에서 중단·기회 복구), `videoEnabled`(샘플 가이드 영상). 응답은 바뀐 뒤 상태입니다.
- 다운로드 대기는 풀지 않아도 3분 뒤 스스로 풀려 worker가 묶이지 않습니다.

음성 파일이 Backend 프로세스 디스크에만 있으므로 **평가 worker도 같은 프로세스에서 돌아야 합니다.** `bootRun`은 기본값(`evaluation.worker.enabled=true`)으로 충분하고, docker compose로 띄울 때는 API 컨테이너에 worker를 켭니다(`EVALUATION_API_WORKER_ENABLED=true`).
- 로컬 Backend에서만 `SPRING_PROFILES_ACTIVE=e2e`로 켭니다. 인증 없이 세션을 발급하고 상태를 바꾸므로 운영에는 절대 설정하지 않습니다. 프로필이 없으면 test-support 경로가 모두 404임을 `TestSupportEndpointDisabledIntegrationTest`가 보장합니다.

### Appium E2E 테스트

루트 `e2e/`는 Backend와 의존성을 섞지 않는 독립 Gradle 프로젝트입니다. 전체 E2E는 시뮬레이터와 Appium 서버가 필요해 로컬에서 수동으로 실행하고, 핵심 흐름 스모크(`./gradlew smokeTest`)만 CI에서 매 PR 실행합니다(「E2E smoke CI」 절). E2E 앱 빌드는 마이크 대신 가짜 녹음기를 쓰지만 마이크 권한 확인은 실제 OS 권한을 따릅니다.

1. Backend를 `e2e` 프로필로 실행합니다(`SPRING_PROFILES_ACTIVE=local,e2e`). docker compose로 띄울 때는 평가 worker를 API 컨테이너에서 켭니다: `EVALUATION_API_WORKER_ENABLED=true docker compose up -d --build backend`
2. 앱을 E2E entry point로 실행합니다: `cd app && LINGKO_FLUTTER_TARGET=lib/main_e2e.dart LINGKO_API_BASE_URL=http://127.0.0.1:8080 ./scripts/run-local.sh ios`
3. Appium 서버를 실행합니다: `appium`
4. 테스트를 실행합니다: `cd e2e && ./gradlew test`

#### 실행 결과를 Notion QA에 기록하기

`scripts/e2e-run.sh`는 위 2~4단계(시뮬레이터 부팅, Appium 실행, 테스트)를 한 번에 돌리고, 결과를 Notion QA의 Test Cycle(실행 회차 1행)과 Test Run(TC마다 1행)에 기록합니다. 테스트가 하나라도 실패하면 0이 아닌 코드로 끝나므로 배포 전 관문으로 씁니다.

```bash
export NOTION_TOKEN=<Notion integration 토큰>   # 저장소와 .env에 넣지 않는다
NOTION_DRY_RUN=1 scripts/e2e-run.sh             # Notion에 쓰지 않고 기록될 요약만 확인
scripts/e2e-run.sh "배포 전"                     # 실행 이유: 코드 변경(기본) | 배포 전 | 반복 측정 | 전체 회귀
```

- Backend(`local,e2e`)는 이미 떠 있다고 보고 `/actuator/health`로 확인만 합니다. 스크립트가 띄우게 하려면 `START_BACKEND=1`을 붙입니다.
- 앱은 시뮬레이터에 설치된 E2E 빌드를 그대로 씁니다. 앱 코드를 바꿨으면 `BUILD_APP=1`로 다시 빌드해 설치합니다. 빌드에 필요한 다른 `--dart-define` 값은 `EXTRA_DART_DEFINES`로 넘깁니다.
- Gradle XML에는 `@Nested` 클래스의 `@DisplayName`(TC ID)이 남지 않으므로, `TcResultListener`가 테스트마다 TC ID와 결과를 `e2e/build/tc-results.jsonl`에 남기고 `scripts/e2e_to_notion.py`가 이 파일을 읽습니다. TC ID가 없는 테스트는 Test Run을 만들지 않고 회차 메모에만 적습니다.
- Notion integration은 Test Case, Test Run, Test Cycle DB에 공유해야 합니다. Test Case는 `Automation`이 `Automated`인 행만 TC ID로 찾습니다.
- 실패한 TC는 Test Run의 `실패 원인`(앱 결함, 환경, 테스트 스크립트)을 직접 고르고, 앱 결함일 때만 Defect를 만듭니다.

요소는 화면 문구(iOS accessibility label, Android content-desc)로 찾습니다. 문구와 찾는 방법은 `e2e/.../pages/` 의 Page 클래스에만 두므로, 앱 문구가 바뀌면 해당 Page 클래스의 상수를 함께 고칩니다.

녹음 TC는 권한 팝업을 누르지 않고 `xcrun simctl privacy`로 시뮬레이터의 LingKo 마이크 권한을 직접 허용·거부합니다. 그래서 macOS·Xcode가 필요하고, 실행 후 시뮬레이터 권한은 허용 상태로 남습니다. 권한을 바꾸면 iOS가 실행 중인 앱을 종료하므로 테스트는 앱을 다시 실행합니다. 시뮬레이터를 여러 대 켜 둔 경우 `-Dios.udid=<UDID>`로 대상을 지정합니다.

법무 문서를 변경할 때 `LegalDocumentSourceSyncTest`로 문서 원본과 서버 제공 리소스의 일치를 확인합니다. 기기 녹음·Presigned PUT·로그인 capability는 해당 플랫폼에서 별도 실행 확인이 필요합니다.

## 문제를 재현할 때

실패 명령, 재현 조건, 비밀값을 제거한 핵심 오류, 실행 환경을 먼저 구분합니다. 외부 서비스 장애와 입력 오류를 섞지 않고 동일 조건의 회귀 테스트로 확인합니다.

[문제 해결 사례](../engineering/case-studies.md) · [오류 코드](../api/error-codes.md)
