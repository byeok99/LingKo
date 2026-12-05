package com.lingko.lingko.api.evaluation;

import com.lingko.lingko.api.evaluation.dto.PracticeHistoryResponse;
import com.lingko.lingko.api.evaluation.dto.PracticeSummaryResponse;
import com.lingko.lingko.api.evaluation.dto.WeakSoundListResponse;
import com.lingko.lingko.api.evaluation.dto.SoundDetailResponse;
import com.lingko.lingko.core.domain.evaluation.service.EvaluationHistoryService;
import com.lingko.lingko.core.domain.evaluation.service.WeakSoundService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 인증된 활성 세션 사용자가 소유한 평가 기록을 page 단위로 제공한다.
 */
@Validated
@RestController
@RequestMapping("/api/evaluations")
@RequiredArgsConstructor
public class EvaluationHistoryController {

    private final EvaluationHistoryService historyService;
    private final WeakSoundService weakSoundService;

    /**
     * 활성 Bearer 세션 사용자의 기록을 제한된 크기의 한 page로 반환한다.
     */
    @GetMapping("/me")
    public PracticeHistoryResponse getMyEvaluationHistory(
            @AuthenticationPrincipal Long userId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size
    ) {
        return historyService.findHistory(
                userId,
                page,
                size
        );
    }

    /**
     * 활성 Bearer 세션 사용자의 전체 기록 평균 점수와 최근 7일·직전 7일 평균을 반환한다(기록 탭 요약 카드).
     * 기록이 없으면 totalPractices 0과 null 평균이다.
     */
    @GetMapping("/me/summary")
    public PracticeSummaryResponse getMyPracticeSummary(@AuthenticationPrincipal Long userId) {
        return historyService.summarize(userId);
    }

    /**
     * 반복해서 틀리는 음절을 평균 점수가 낮은 순으로 반환한다.
     *
     * Home은 상위 3개만 쓰지만 Sound detail 진입 등 다른 화면이 더 넓은 목록을 필요로 할 수 있어
     * 개수를 요청 측이 정하게 두고 상한만 고정한다.
     */
    @GetMapping("/me/weak-sounds")
    public WeakSoundListResponse getMyWeakSounds(
            @AuthenticationPrincipal Long userId,
            @RequestParam(defaultValue = "3") @Min(1) @Max(20) int limit
    ) {
        return weakSoundService.findWeakSounds(
                userId,
                limit
        );
    }

    /**
     * 음절 하나의 누적 성적과 과거 시도·다음 후보를 한 번에 반환한다.
     *
     * 세 자료를 따로 조회하면 시점이 어긋나 머리말의 평균·횟수와 아래 목록이 맞지 않게 보인다.
     * 경로 변수는 한글 한 글자를 기대하지만, 길이 상한만 두고 형식 검증은 service가 맡는다.
     * 한글이 아닌 값이 오면 빈 결과가 되어 400을 돌려줄 만한 오류가 아니다.
     */
    @GetMapping("/me/sounds/{character}")
    public SoundDetailResponse getMySoundDetail(
            @AuthenticationPrincipal Long userId,
            @PathVariable @NotBlank @Size(max = 8) String character
    ) {
        return weakSoundService.findSoundDetail(
                userId,
                character
        );
    }
}
