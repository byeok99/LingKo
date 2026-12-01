package com.lingko.lingko.api.legal;

import com.lingko.lingko.api.legal.dto.AiProcessingConsentRequest;
import com.lingko.lingko.api.legal.dto.AiProcessingConsentResponse;
import com.lingko.lingko.core.domain.legal.service.AiProcessingConsentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** 인증 사용자 자신의 AI 전송 허용 상태 조회와 명시적 허용·철회를 제공한다. */
@RestController
@RequestMapping("/api/legal/ai-consent")
@RequiredArgsConstructor
public class AiProcessingConsentController {
    private final AiProcessingConsentService service;

    @GetMapping
    public AiProcessingConsentResponse get(@AuthenticationPrincipal Long userId) {
        return service.getStatus(userId);
    }

    @PostMapping
    public AiProcessingConsentResponse record(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody AiProcessingConsentRequest request) {
        return service.record(userId, request.granted(), request.noticeVersion());
    }
}
