package com.lingko.lingko.api.auth;

import com.lingko.lingko.core.domain.auth.exception.AuthException;
import com.lingko.lingko.core.domain.auth.service.ActiveSessionAuthenticator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * API 전체를 기본 거부(default-deny)로 두고 로그인 전에 필요한 endpoint만 명시적으로 연다.
 *
 * <p>도입 전에는 controller마다 {@link ActiveSessionAuthenticator}를 직접 호출해야 했고, 새 endpoint에서 호출을
 * 빠뜨리면 인증 없이 열렸다. 이제 아래 공개 목록에 없는 경로는 Bearer 인증 없이 401이 된다.
 * 새 공개 endpoint를 추가할 때만 이 목록을 고친다.</p>
 *
 * <p>보호 endpoint controller는 {@code @AuthenticationPrincipal Long userId}로 사용자를 받고 null 검사를 하지 않는다.
 * 이 chain이 인증된 요청만 통과시키는 것이 그 전제이므로, 사용자 ID를 받는 handler를 공개 목록에 넣으면 안 된다
 * ({@code SecurityFilterChainIntegrationTest}가 검사).</p>
 *
 * <p>모바일 앱 전용 Bearer API라 cookie 세션·CSRF·form login·HTTP Basic은 쓰지 않는다. 401 본문은
 * entry point가 {@link AuthException}을 GlobalExceptionHandler로 넘겨, controller에서 인증 실패가 났을 때와
 * 같은 {@code AUTHENTICATION_FAILED} ErrorResponse(request id 포함)로 응답한다.</p>
 *
 * <p>servlet 웹 애플리케이션에서만 로드한다. evaluation-worker는 같은 jar를 웹 서버 없이
 * ({@code SPRING_MAIN_WEB_APPLICATION_TYPE=none}) 실행하므로 {@code HttpSecurity}가 없어 기동이 실패한다.</p>
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            ActiveSessionAuthenticator authenticator,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver
    ) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 아래 GET /api/sentences/* 공개 규칙보다 먼저 와야 저장 문장 목록이 열리지 않는다.
                        .requestMatchers("/api/sentences/saved/**").authenticated()
                        .requestMatchers(HttpMethod.POST,
                                "/api/auth/oauth/login",
                                "/api/auth/review/login",
                                "/api/auth/token/refresh",
                                // 로그아웃은 Access token이 아니라 body의 Refresh token으로 세션을 찾는다.
                                "/api/auth/logout",
                                "/api/pronunciation/convert",
                                "/api/pronunciation/prepare",
                                // 폐기된 클라이언트 지급 경로. 구버전 앱에 401이 아닌 410을 계속 돌려준다.
                                "/api/quota/ad-rewards"
                        ).permitAll()
                        .requestMatchers(HttpMethod.GET,
                                // 추천 목록(/recommended)과 단건 조회(/{sentenceId})
                                "/api/sentences/*",
                                "/api/legal/consent/policy",
                                "/legal/*",
                                // AdMob 서버가 서명으로 호출하므로 Bearer가 없다. 서명 검증은 controller가 한다.
                                "/api/quota/ad-rewards/ssv",
                                "/actuator/health",
                                "/actuator/health/**",
                                // 노출 여부는 management exposure가 결정한다(기본 꺼짐, 관측 override에서만 켬).
                                "/actuator/prometheus",
                                "/app-ads.txt",
                                "/robots.txt"
                        ).permitAll()
                        // SPRINGDOC_ENABLED=false(기본)면 mapping 자체가 없어 404다.
                        .requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**")
                        .permitAll()
                        // e2e profile에서만 controller가 등록된다. 다른 profile에서는 401이 아닌 404여야 한다.
                        .requestMatchers("/test-support/**").permitAll()
                        // 공개 endpoint의 예외가 container error page로 forward될 때 401로 덮이지 않게 한다.
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(handling -> handling.authenticationEntryPoint((request, response, exception) ->
                        exceptionResolver.resolveException(
                                request, response, null, new AuthException("Authentication required")
                        )
                ))
                .addFilterBefore(
                        new BearerAuthenticationFilter(authenticator, exceptionResolver),
                        AnonymousAuthenticationFilter.class
                );
        return http.build();
    }
}
