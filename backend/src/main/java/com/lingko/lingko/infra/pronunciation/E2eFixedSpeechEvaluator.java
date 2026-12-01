package com.lingko.lingko.infra.pronunciation;

import com.lingko.lingko.core.domain.evaluation.dto.AssessmentResult;
import com.lingko.lingko.core.domain.evaluation.service.SpeechEvaluator;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * E2E 전용 발음 평가기. Azure 대신 정해진 점수를 돌려준다.
 *
 * <p>로컬·CI E2E에는 Azure 자격증명이 없고, 실제 평가는 비용이 들며 점수가 매번 달라 화면 검증이 흔들린다.
 * 그래서 기준 문장(표준 발음)을 공백으로 나눈 어절마다 위치·글자가 일치하는 단어 점수를 만들어, 운영과 같은
 * "단어 점수 신뢰 가능" 판정(EvaluationService.hasReliableWordScores)을 그대로 통과하게 한다. 음절 점수는 운영처럼
 * 쓰지 않는다(characterScoresAvailable=false).</p>
 *
 * <p>{@code e2e.fake-evaluation.delay-ms}만큼 기다린 뒤 결과를 돌려준다. 평가 대기 화면을 E2E가 볼 수 있게 하려는 것이다.
 * {@code e2e} 프로필에서만 등록되고 {@link Primary}로 Azure 구현 대신 주입된다. 발음 품질 자체는 검증하지 않는다.</p>
 */
@Primary
@Profile("e2e")
@Component
public class E2eFixedSpeechEvaluator implements SpeechEvaluator {

    /** 종합·발음 점수. 세부 점수와 일부러 다르게 둬 화면이 값을 섞어 보여 주는지 구분한다. */
    public static final double PRONUNCIATION_SCORE = 85;
    public static final double ACCURACY_SCORE = 84;
    public static final double FLUENCY_SCORE = 80;
    public static final double COMPLETENESS_SCORE = 90;
    /** 모든 어절에 같은 점수를 준다. */
    public static final double WORD_SCORE = 82;

    private final long delayMs;

    public E2eFixedSpeechEvaluator(@Value("${e2e.fake-evaluation.delay-ms:2000}") long delayMs) {
        this.delayMs = delayMs;
    }

    @Override
    public AssessmentResult evaluate(String audioPath, String referenceText) {
        pause();
        List<AssessmentResult.WordScore> words = new ArrayList<>();
        String[] referenceWords = referenceText.trim().split("\\s+");
        for (int position = 0; position < referenceWords.length; position++) {
            words.add(new AssessmentResult.WordScore(position, referenceWords[position], WORD_SCORE));
        }
        return AssessmentResult.builder()
                .pronunciationScore(PRONUNCIATION_SCORE)
                .accuracyScore(ACCURACY_SCORE)
                .fluencyScore(FLUENCY_SCORE)
                .completenessScore(COMPLETENESS_SCORE)
                .recognizedText(referenceText.trim())
                .characterScoresAvailable(false)
                .characterScores(List.of())
                .wordScoresAvailable(true)
                .wordScores(words)
                .build();
    }

    private void pause() {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("fake evaluation interrupted", exception);
        }
    }
}
