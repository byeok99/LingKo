# 인증 흐름

## 로그인 순서

```mermaid
sequenceDiagram
    participant U as User
    participant A as Flutter App
    participant P as Google / Apple
    participant B as Backend
    participant D as MySQL

    U->>A: 로그인 수단 선택
    A->>B: GET /api/legal/consent/policy (인증 없음)
    B-->>A: 현재 documentVersion
    A->>U: 동의 화면 표시 (필수 2건·선택 1건)
    U->>A: 동의
    A->>P: 선택한 provider 인증
    P-->>A: ID Token
    A->>B: POST /api/auth/oauth/login
    B->>P: provider별 ID Token 검증
    P-->>B: 사용자 식별 정보
    B->>D: 사용자 생성 또는 프로필 갱신
    B->>D: Refresh Token 해시 세션 저장
    B-->>A: Access/Refresh JWT + 사용자 정보
    A->>A: Secure Storage 저장
    A->>B: POST /api/legal/consent
    B->>D: 문서 버전별 동의 기록
    B-->>A: required=false
```

동의는 **계정이 만들어지기 전에** 받습니다. 계정 생성 후에 받으면 거부한 사용자의 개인정보가 이미 서버에 생긴 상태가 되어 즉시 삭제하는 경로를 따로 만들어야 합니다. 화면을 열기 전 공개 정책 endpoint에서 현재 버전을 받아 앱·서버의 배포 시점 차이를 제거합니다. 이 조회가 실패하면 인증을 시작하지 않는 fail-closed 방식입니다. 기록 자체는 사용자에게 귀속되어야 하므로 로그인 성공 직후에 전송합니다.

## 요청 계약

`POST /api/auth/oauth/login`

```json
{
  "provider": "GOOGLE",
  "idToken": "google-id-token"
}
```

Apple 요청은 `provider=APPLE`, `idToken`, `rawNonce`, 선택 `displayName`을 사용합니다. 앱은
cryptographically secure raw nonce를 만들고 SHA-256 값만 Apple 요청에 전달합니다. Backend는 Apple
공개 JWK로 RS256 서명을 확인하고 issuer, App ID audience, 만료, subject, token nonce를 검증합니다.
Apple 이름은 최초 승인 응답에만 있으므로 이후 null 응답은 저장된 이름을 지우지 않습니다.

iOS 서명에 `com.apple.developer.applesignin = [Default]` entitlement가 필요합니다.
Backend audience 기본값은 `com.byeok.lingko`이며 `APPLE_CLIENT_ID`로 변경할 수 있습니다.
빈 값은 시작 시 validation 실패로 처리합니다. Xcode Bundle ID, Developer Portal App ID,
배포 provisioning profile의 capability가 일치해야 하며 unsigned 빌드로 로그인 성공을
증명할 수 없습니다. Apple 인증 창 취소는 로그인 장애 메시지와 구분합니다.

가입 동의는 AI 전송 허용을 포함하지 않습니다. AI 허용·철회는 로그인 후
`/api/legal/ai-consent`로 별도 기록하며 평가 전 고지를 표시합니다.

응답에는 `tokenType`, `accessToken`, `refreshToken`, `expiresInSeconds`, `user`가 포함됩니다.

## 인증 API 사용

Backend는 Spring Security filter chain으로 **기본 거부** 정책을 씁니다. 아래 공개 목록에 없는 모든 경로는 `Authorization: Bearer <access-token>`이 필요합니다. filter는 JWT 서명·만료와 DB 세션 활성 여부를 함께 확인하므로, 로그아웃하거나 재사용 탐지로 폐기된 세션의 Access Token은 만료 전이라도 즉시 거부됩니다. 설정은 `backend/.../api/auth/SecurityConfig.java`에 있습니다.

토큰이 없거나 형식이 올바르지 않거나 검증에 실패하면 `401 AUTHENTICATION_FAILED`를 반환합니다. 인증은 요청 본문 검증과 경로 매칭보다 먼저 일어나므로, 보호 경로에 토큰 없이 보낸 요청은 본문이 잘못됐거나 경로·method가 없어도 `401`입니다. 세션 조회 자체가 실패(DB 장애 등)하면 `401`이 아니라 `500 INTERNAL_SERVER_ERROR`를 반환해 앱이 정상 세션을 로그아웃하지 않게 합니다.

인증 없이 호출할 수 있는 공개 endpoint는 다음과 같습니다. 공개 endpoint는 잘못된 토큰이 함께 와도 무시하고 처리합니다.

| 경로 | 공개 이유 |
|---|---|
| `POST /api/auth/oauth/login`, `/review/login`, `/token/refresh`, `/logout` | 로그인 전 호출, 로그아웃은 body의 Refresh Token으로 세션을 찾음 |
| `GET /legal/{document}`, `GET /api/legal/consent/policy` | 가입 전 사용자와 스토어 심사자가 문서·현재 버전을 확인. 사용자 데이터 없음 |
| `GET /api/sentences/recommended`, `GET /api/sentences/{sentenceId}` | 공용 추천 문장 |
| `POST /api/pronunciation/convert`, `POST /api/pronunciation/prepare` | 표준 발음 변환. 사용자 데이터 없음 |
| `GET /api/quota/ad-rewards/ssv` | AdMob 서버 callback. 서명으로 검증 |
| `POST /api/quota/ad-rewards` | 폐기된 경로. 구버전 앱에 `410`을 반환 |
| `GET /actuator/health`, `/actuator/prometheus`, `/app-ads.txt`, `/robots.txt` | 운영 probe·정적 파일. prometheus는 노출 설정이 켜진 경우에만 존재 |
| `/v3/api-docs`, `/swagger-ui/**`, `/test-support/**` | 각각 `SPRINGDOC_ENABLED`, `e2e` profile에서만 등록되며 그 외에는 `404` |

## 모바일 세션

- 세션은 `flutter_secure_storage`에 저장합니다.
- 신규 로그인은 `GET /api/legal/consent/policy`를 먼저 호출해 서버의 현재 버전으로 동의 화면을 구성합니다. 조회 실패 시 인증을 시작하지 않습니다.
- 앱 시작 시 저장된 세션을 복원한 뒤 `GET /api/legal/consent`로 현재 문서 버전의 동의 여부를 확인합니다. 재동의가 필요하거나 상태를 확인할 수 없으면 Home을 열지 않고 동의 화면을 유지하는 fail-closed로 처리합니다.
- 동의 POST가 실패해도 후속 상태 조회가 `required=false`이면 응답만 유실된 것으로 보고 Home으로 진행합니다. 서버 버전이 바뀌어 `required=true`이면 이전 체크를 초기화하고 새 문서를 다시 확인하게 합니다.
- 보호 API가 `401`을 반환하면 Refresh Token으로 한 번 갱신하고 원 요청을 한 번만 재시도합니다.
- 동시에 여러 요청이 `401`을 받아도 앱은 하나의 refresh 요청만 실행합니다.
- refresh가 실패하거나 재시도도 `401`이면 로컬 세션을 삭제하고 로그인 화면으로 이동합니다.
- 로그아웃 시 현재 기기의 서버 세션을 폐기하고 로컬 세션을 삭제합니다.

## Refresh Token 회전과 폐기

```mermaid
sequenceDiagram
    participant A as Flutter App
    participant B as Backend
    participant D as MySQL

    A->>B: POST /api/auth/token/refresh
    B->>B: JWT 서명·typ·sid·sub·exp 검증
    B->>D: sid 세션 행 비관적 잠금
    B->>D: 현재 token hash 일치 확인
    B->>D: 새 token hash로 원자적 교체
    B-->>A: 회전된 Access/Refresh Token
    A->>A: Secure Storage 교체
```

- 서버는 Refresh Token 원문이 아니라 SHA-256 해시만 저장합니다.
- 각 로그인은 독립적인 기기 세션 `sid`를 생성합니다.
- Access Token도 같은 `sid`를 포함하며 보호 API는 DB 세션이 활성 상태인지 확인합니다.
- 회전 전 토큰이 다시 사용되면 재사용 공격으로 간주하고 해당 `sid` 세션 전체를 폐기합니다.
- 로그아웃 또는 재사용 탐지로 세션이 폐기되면 해당 세션의 Access Token도 남은 만료 시간과 관계없이 보호 API에서 거부됩니다.
- Refresh Token 절대 만료는 로그인 시점부터 기본 14일이며 회전으로 연장하지 않습니다.
- 현재 로그아웃은 현재 기기 세션만 폐기합니다. 다른 기기 세션에는 영향을 주지 않습니다.

## 금지 사항

- ID Token, Access Token, Refresh Token, JWT 비밀키를 로그에 남기지 않습니다.
- `.env` 또는 실제 OAuth 비밀값을 커밋하지 않습니다.
- 모바일 앱에 서버 JWT 비밀키나 Google Client Secret을 포함하지 않습니다.
- 모바일 앱과 저장소에 심사용 접근 코드, review 계정 비밀번호, 고정 JWT를 포함하지 않습니다.
