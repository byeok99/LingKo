# ADR-0010 Spring Security 기본 거부 filter chain

- 상태: 승인
- 날짜: 2026-12-01

## 배경

[ADR-0002](0002-google-oauth-and-jwt.md)의 Access Token 검증(JWT 서명·만료 + `sid` 세션 활성 확인)은 `ActiveSessionAuthenticator`가 담당합니다. 도입 전에는 각 controller가 `Authorization` header를 직접 받아 이 서비스를 호출했습니다. 이 구조에서는 기본 동작이 "허용"이어서, 새 endpoint가 호출을 빠뜨리면 인증 없이 열렸고 이를 막는 장치가 코드 리뷰뿐이었습니다.

## 결정

Spring Security filter chain을 도입하고 **기본 거부**로 운영합니다.

- 공개 endpoint는 `SecurityConfig`에 method와 경로로 명시하고, 나머지는 모두 인증을 요구합니다. 목록은 [인증 흐름](../authentication-flow.md#인증-api-사용)에 있습니다.
- 토큰 검증은 기존 `ActiveSessionAuthenticator`를 감싼 `OncePerRequestFilter` 하나로 처리합니다. 사용자 ID(`Long`)를 principal로 두고, controller는 `@AuthenticationPrincipal Long userId`로 받습니다.
- 잘못된 토큰은 filter에서 바로 거부하지 않고 익명으로 진행합니다. 공개 endpoint가 만료된 토큰과 함께 호출돼도 도입 전처럼 성공하게 하기 위해서입니다. 보호 경로의 401은 entry point가 `GlobalExceptionHandler`로 넘겨 기존 `AUTHENTICATION_FAILED` ErrorResponse 형식을 유지합니다.
- 세션 조회 자체가 실패하면(DB 장애) 401이 아니라 500으로 응답합니다. 401을 받은 앱이 정상 세션을 로그아웃시키지 않게 하기 위해서입니다.
- 쿠키 세션을 쓰지 않는 stateless Bearer API이므로 CSRF·form login·HTTP Basic·기본 in-memory 사용자는 끕니다.
- Role과 method security(`@PreAuthorize`)는 도입하지 않습니다. 역할 구분이 없고, 리소스 소유권 검사는 지금처럼 domain service가 맡습니다.
- Swagger UI·OpenAPI 문서 경로는 공개 목록에 있지만 `SPRINGDOC_ENABLED`(기본 false)가 켜진 로컬에서만 mapping이 생깁니다. 운영 compose는 이 값을 설정하지 않으므로 운영에서는 계속 노출하지 않습니다.

## 대안

- **controller 수동 호출 유지 + 리뷰 체크리스트**: 누락을 구조적으로 막지 못합니다.
- **`spring-boot-starter-oauth2-resource-server`의 JwtDecoder**: 서명·만료 검증은 대신해 주지만, 로그아웃·재사용 탐지로 폐기된 세션을 즉시 거부하려면 결국 DB 세션 확인을 따로 붙여야 합니다. 의존성만 늘어납니다.
- **HandlerInterceptor로 직접 기본 거부 구현**: 가능하지만 공개 경로 matcher, 401 처리, 보안 header를 직접 유지해야 합니다.

## 결과

- 새 endpoint는 공개 목록에 추가하지 않는 한 인증이 필요합니다. `SecurityFilterChainIntegrationTest`가 미등록 경로의 기본 거부와, `@AuthenticationPrincipal` handler가 공개 목록에 들어가지 않았는지를 검사합니다.
- 토큰 없이 보호 경로를 호출하면 경로·method·본문 오류보다 401이 먼저 판정됩니다. 그래서 토큰 없는 요청에는 404·405·400 대신 401이 나갈 수 있습니다.
- Spring Security 기본 보안 header(`X-Content-Type-Options`, `X-Frame-Options`, HTTPS의 HSTS, controller가 따로 정하지 않은 응답의 `Cache-Control: no-cache, no-store`)가 붙습니다.
- 공개 endpoint를 추가할 때는 `SecurityConfig`와 인증 흐름 문서의 공개 목록을 함께 고쳐야 합니다.
