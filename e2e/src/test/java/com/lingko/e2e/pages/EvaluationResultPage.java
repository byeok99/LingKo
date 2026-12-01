package com.lingko.e2e.pages;

import com.lingko.e2e.support.Ui;
import io.appium.java_client.AppiumDriver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

/**
 * 녹음을 멈춘 뒤의 평가 진행(대기)·결과 화면. 화면 글자와 요소 찾는 방법은 이 클래스 안에만 둔다.
 *
 * <p>평가는 업로드 → 작업 생성 → 서버 worker 평가 → 상태 폴링 순서의 비동기 흐름이라, 앱은 멈춘 직후 대기 화면('Scoring')을
 * 보여 주고 평가가 끝나면 결과 화면('Result')으로 바꾼다.</p>
 */
public class EvaluationResultPage {

    // 평가 진행 중 화면 제목(evaluation_progress_panel.dart)
    private static final String WAITING_TITLE = "Scoring";
    // 결과 화면 제목(result_screen.dart)
    private static final String RESULT_TITLE = "Result";
    // 점수 카드 label: "85\nAccuracy 84\nFluency 80\nFull sentence 90\n요약". 화면 글자가 한 label로 합쳐져 보인다
    private static final Pattern SCORE_CARD = Pattern.compile("^(\\d+)\\nAccuracy (\\d+)\\nFluency (\\d+)\\nFull sentence (\\d+)");
    // 단어 버튼 label: "단어, score 82. Show syllables." 또는 "단어, score unavailable. ..."
    private static final Pattern WORD_BUTTON = Pattern.compile("^(.+), score (\\d+|unavailable)\\. Show syllables\\.$");
    // 평가 대기·결과 전환은 서버 worker 처리 시간에 달려 있어 화면 대기보다 넉넉히 기다린다
    private static final Duration EVALUATION_TIMEOUT = Duration.ofSeconds(60);

    private final AppiumDriver driver;

    public EvaluationResultPage(AppiumDriver driver) {
        this.driver = driver;
    }

    /** 평가 대기 화면('Scoring')이 나타나는지. 평가가 아주 빨리 끝나면 지나갈 수 있어 짧게만 기다린다. */
    public boolean showsWaiting() {
        try {
            new WebDriverWait(driver, Duration.ofSeconds(10))
                    .until(ExpectedConditions.presenceOfElementLocated(Ui.text(WAITING_TITLE)));
            return true;
        } catch (TimeoutException notShown) {
            return false;
        }
    }

    /** 평가가 끝나 결과 화면의 점수 카드가 보일 때까지 기다린다. 시간 안에 안 되면(평가 실패 등) 실패한다. */
    public EvaluationResultPage waitUntilResult() {
        new WebDriverWait(driver, EVALUATION_TIMEOUT)
                .until(d -> !d.findElements(Ui.text(RESULT_TITLE)).isEmpty() && !scores().isEmpty());
        return this;
    }

    /**
     * 점수 카드의 종합·세부 점수. 키는 "Overall", "Accuracy", "Fluency", "Full sentence"이고, 카드가 없으면 빈 맵이다.
     * 화면의 'Full sentence'는 서버 completeness 점수다.
     */
    public Map<String, Integer> scores() {
        for (WebElement text : driver.findElements(Ui.staticTexts(driver))) {
            Matcher card = SCORE_CARD.matcher(Ui.labelOf(driver, text));
            if (card.find()) {
                Map<String, Integer> scores = new LinkedHashMap<>();
                scores.put("Overall", Integer.parseInt(card.group(1)));
                scores.put("Accuracy", Integer.parseInt(card.group(2)));
                scores.put("Fluency", Integer.parseInt(card.group(3)));
                scores.put("Full sentence", Integer.parseInt(card.group(4)));
                return scores;
            }
        }
        return Map.of();
    }

    /** 'Pronunciation by word'의 단어별 점수를 화면 순서대로. 값은 점수 숫자이거나 "unavailable"이다. 단어는 표준 발음 어절이다. */
    public Map<String, String> wordScores() {
        List<WebElement> buttons = new ArrayList<>(driver.findElements(Ui.textContaining(driver, ". Show syllables.")));
        buttons.sort(Comparator.comparingInt((WebElement b) -> b.getRect().getY()).thenComparingInt(b -> b.getRect().getX()));
        Map<String, String> words = new LinkedHashMap<>();
        for (WebElement button : buttons) {
            Matcher word = WORD_BUTTON.matcher(Ui.labelOf(driver, button));
            if (word.find()) {
                words.put(word.group(1), word.group(2));
            }
        }
        return words;
    }
}
