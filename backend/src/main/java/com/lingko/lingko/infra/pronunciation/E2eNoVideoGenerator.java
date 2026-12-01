package com.lingko.lingko.infra.pronunciation;

import com.lingko.lingko.core.domain.evaluation.service.VideoGenerator;
import com.lingko.lingko.core.domain.evaluation.dto.VideoType;
import java.util.List;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * E2E 전용 가이드 영상 생성기. Replicate·FFmpeg를 부르지 않고 "생성 영상 없음"(null)을 돌려준다.
 *
 * <p>GuideMediaResolver는 null을 받으면 운영의 공급자 장애 때처럼 정적 첫 프레임으로 강등하므로, 평가 결과는 그대로 만들어진다.
 * 로컬·CI E2E에는 Replicate 자격증명이 없고, 영상 생성은 느리고 비용이 들기 때문이다. 영상 재생 TC는 이 생성기로 검증할 수 없다.
 * {@code e2e} 프로필에서만 등록되고 {@link Primary}로 실제 생성기 대신 주입된다.</p>
 */
@Primary
@Profile("e2e")
@Component
public class E2eNoVideoGenerator implements VideoGenerator {

    @Override
    public String generate(List<List<String>> urlPairs, String syllable, VideoType type) {
        return null;
    }
}
