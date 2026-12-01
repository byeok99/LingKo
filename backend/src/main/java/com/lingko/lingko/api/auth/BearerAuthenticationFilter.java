package com.lingko.lingko.api.auth;

import com.lingko.lingko.core.domain.auth.exception.AuthException;
import com.lingko.lingko.core.domain.auth.service.ActiveSessionAuthenticator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.IOException;

/**
 * Authorization header의 Bearer access token을 {@link ActiveSessionAuthenticator}로 검증해
 * 사용자 ID({@code Long})를 SecurityContext principal로 올린다.
 *
 * <p>JWT 서명·만료와 DB 세션 폐기 확인은 기존 서비스가 그대로 맡는다. 이 filter는 그 결과를 Spring Security에
 * 연결할 뿐이다. {@link SecurityConfig}가 {@code @Component} 대신 직접 생성해 servlet filter로 이중 등록되지 않게 한다.</p>
 *
 * <p>token이 잘못돼도 여기서 401로 끝내지 않고 익명으로 진행한다. 공개 endpoint는 원래 Authorization header를
 * 무시했으므로 앱이 만료된 token을 실어 보내도 계속 성공해야 한다. 보호 endpoint 거부는 SecurityConfig의
 * 인가 규칙과 entry point가 한곳에서 결정한다.</p>
 */
public class BearerAuthenticationFilter extends OncePerRequestFilter {

    private final ActiveSessionAuthenticator authenticator;
    private final HandlerExceptionResolver exceptionResolver;

    BearerAuthenticationFilter(ActiveSessionAuthenticator authenticator, HandlerExceptionResolver exceptionResolver) {
        this.authenticator = authenticator;
        this.exceptionResolver = exceptionResolver;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId;
        try {
            userId = authenticator.authenticateBearer(authorization);
        } catch (AuthException invalidToken) {
            filterChain.doFilter(request, response);
            return;
        } catch (RuntimeException unavailable) {
            // DB 장애처럼 token 유효성을 판단할 수 없는 경우다. 401로 바꾸면 앱이 정상 세션을 로그아웃시킬 수 있으므로
            // controller에서 같은 예외가 났을 때와 똑같이 GlobalExceptionHandler의 500 응답으로 넘긴다.
            exceptionResolver.resolveException(request, response, null, unavailable);
            return;
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(userId, null, AuthorityUtils.NO_AUTHORITIES)
        );
        SecurityContextHolder.setContext(context);
        filterChain.doFilter(request, response);
    }
}
