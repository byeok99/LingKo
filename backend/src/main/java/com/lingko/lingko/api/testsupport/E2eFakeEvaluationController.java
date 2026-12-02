package com.lingko.lingko.api.testsupport;

import com.lingko.lingko.infra.pronunciation.E2eFakeEvaluationControl;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * E2E 전용 가짜 평가 제어 endpoint. 테스트가 평가 실패·지연·평가 전 대기·가이드 영상 여부를 실행 중에 바꾼다.
 *
 * <p>평가 기회 복구, 화면 이탈 후 복귀, 평가 전 AI 동의 철회, 가이드 영상 재생 TC가 운영 평가 흐름을 그대로 타면서
 * 외부 서비스 결과만 바꾸기 위해 쓴다. 다른 test-support 경로처럼 {@code e2e} 프로필에서만 등록되고, 프로필이 없으면 404다.
 * 인증하지 않는 이유도 같다(로컬·CI 전용 Backend에서 E2E 코드가 직접 부른다).</p>
 */
@Profile("e2e")
@RestController
@RequiredArgsConstructor
class E2eFakeEvaluationController {

    // 영상 생성을 켰을 때 생성기가 돌려주는 URL의 실제 파일. 단색 배경에 사각형이 움직이는 2초짜리 H.264 영상이다
    private static final Resource GUIDE_VIDEO = new ClassPathResource("e2e/guide-video.mp4");

    private final E2eFakeEvaluationControl control;

    /**
     * 넘긴 항목만 바꾼다. 의미는 {@link E2eFakeEvaluationControl#update}와 같다. delayMs가 음수면 400이다.
     * 응답은 바꾼 뒤 상태라 테스트가 의도한 값으로 바뀌었는지 확인할 수 있다.
     */
    @PutMapping("/test-support/fake-evaluation")
    public FakeEvaluationState update(
            @RequestParam(required = false) Long delayMs,
            @RequestParam(required = false) Boolean failing,
            @RequestParam(required = false) Boolean holdDownload,
            @RequestParam(required = false) Boolean videoEnabled
    ) {
        control.update(delayMs, failing, holdDownload, videoEnabled);
        return FakeEvaluationState.of(control);
    }

    /** 기본값(2초 뒤 고정 점수, 실패 없음, 대기 없음, 영상 없음)으로 되돌린다. 바꾼 테스트는 끝날 때 반드시 부른다. */
    @DeleteMapping("/test-support/fake-evaluation")
    public FakeEvaluationState reset() {
        control.reset();
        return FakeEvaluationState.of(control);
    }

    /**
     * 영상 생성을 켰을 때 앱 가이드 시트가 재생하는 샘플 영상. 앱의 영상 플레이어는 인증 헤더 없이 URL을 연다.
     * iOS 플레이어는 Range 요청으로 영상을 받는데, Resource 본문은 Spring MVC가 Range(206)를 처리한다.
     */
    @GetMapping("/test-support/guide-video.mp4")
    public ResponseEntity<Resource> guideVideo() {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("video/mp4")).body(GUIDE_VIDEO);
    }

    /** 현재 가짜 평가 설정. */
    record FakeEvaluationState(long delayMs, boolean failing, boolean holdDownload, boolean videoEnabled) {

        static FakeEvaluationState of(E2eFakeEvaluationControl control) {
            return new FakeEvaluationState(
                    control.delayMs(), control.failing(), control.holdDownload(), control.videoEnabled());
        }
    }
}
