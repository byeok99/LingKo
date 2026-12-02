package com.lingko.lingko.infra.pronunciation;

import com.lingko.lingko.core.domain.evaluation.service.VideoGenerator;
import com.lingko.lingko.core.domain.evaluation.dto.VideoType;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * E2E 전용 가이드 영상 생성기. Replicate·FFmpeg를 부르지 않는다.
 *
 * <p>기본은 "생성 영상 없음"(null)이다. GuideMediaResolver는 null을 받으면 운영의 공급자 장애 때처럼 정적 첫 프레임으로
 * 강등하므로, 평가 결과는 그대로 만들어진다. 로컬·CI E2E에는 Replicate 자격증명이 없고, 영상 생성은 느리고 비용이 들기 때문이다.</p>
 *
 * <p>{@link E2eFakeEvaluationControl}에서 영상을 켜면 Backend가 직접 내려주는 샘플 영상
 * ({@code GET /test-support/guide-video.mp4}) URL을 돌려줘 가이드 영상 재생 TC를 검증한다. GuideMediaResolver는 생성 URL을
 * 음절 행에 저장해 다음 평가부터 재사용하므로, 영상 없음을 확인하는 TC는 영상을 켠 적 없는 음절의 문장을 써야 한다.
 * worker thread에는 요청 context가 없어 URL은 {@code e2e.public-base-url}(시뮬레이터가 접속하는 Backend 주소)로 만든다.
 * {@code e2e} 프로필에서만 등록되고 {@link Primary}로 실제 생성기 대신 주입된다.</p>
 */
@Primary
@Profile("e2e")
@Component
public class E2eNoVideoGenerator implements VideoGenerator {

    private final E2eFakeEvaluationControl control;
    private final String publicBaseUrl;

    public E2eNoVideoGenerator(
            E2eFakeEvaluationControl control,
            @Value("${e2e.public-base-url:http://127.0.0.1:8080}") String publicBaseUrl
    ) {
        this.control = control;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    @Override
    public String generate(List<List<String>> urlPairs, String syllable, VideoType type) {
        return control.videoEnabled() ? publicBaseUrl + "/test-support/guide-video.mp4" : null;
    }
}
