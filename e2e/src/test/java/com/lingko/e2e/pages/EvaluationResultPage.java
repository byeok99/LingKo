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
import org.openqa.selenium.By;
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
    // 제출 뒤 대기 화면이 뜨기까지 기다리는 최대 시간. CI 앱 API timeout(30초) + 여유
    private static final Duration WAITING_APPEAR_TIMEOUT = Duration.ofSeconds(40);
    // 결과 화면 제목(result_screen.dart)
    private static final String RESULT_TITLE = "Result";
    // 점수 카드 label: "85\nGood\nAccuracy 84\nFluency 80\nFull sentence 90\n요약". 화면 글자가 한 label로 합쳐져 보인다.
    // 총점 아래 등급 줄은 서버가 등급을 주지 않으면 없다
    private static final Pattern SCORE_CARD =
            Pattern.compile("^(\\d+)\\n(?:([A-Za-z][A-Za-z ]*)\\n)?Accuracy (\\d+)\\nFluency (\\d+)\\nFull sentence (\\d+)");
    // 음절 칩 label(word_syllable_explorer.dart): "천. Open pronunciation guide."
    private static final String SYLLABLE_SUFFIX = ". Open pronunciation guide.";
    // 단어 버튼 label: "단어, score 82. Show syllables." 또는 "단어, score unavailable. ..."
    private static final Pattern WORD_BUTTON = Pattern.compile("^(.+), score (\\d+|unavailable)\\. Show syllables\\.$");
    // 대기 화면 왼쪽 위 버튼(evaluation_progress_panel.dart tooltip). 평가는 계속되고 홈 탭으로 나간다
    private static final String KEEP_PRACTISING = "Keep practising";
    // 평가가 최종 실패했을 때 대기 화면이 바꿔 보여 주는 제목·안내와 두 버튼. 제목·안내는 진행 단계 목록과 한 요소로 합쳐져
    // ("Evaluation stopped\nWe could not complete ...\nThe evaluation did not finish. ...") 부분 일치로 찾는다
    private static final String FAILURE_TITLE = "We could not complete the evaluation";
    private static final String FAILURE_MESSAGE =
            "The evaluation did not finish. Retry with the saved recording when available.";
    // 일시 장애 실패는 같은 녹음 재시도만 준다. 'Record again'은 녹음 형식 오류(INVALID_AUDIO)일 때만 보인다(evaluation_progress_panel.dart)
    private static final String RETRY_RECORDING = "Retry with this recording";
    // 결과 화면 오른쪽 위 저장 버튼 tooltip(result_screen.dart). 저장 전·후로 글자가 바뀐다
    private static final String SAVE = "Save this sentence";
    private static final String SAVED = "Saved";
    // 평가 대기·결과 전환은 서버 worker 처리 시간에 달려 있어 화면 대기보다 넉넉히 기다린다
    private static final Duration EVALUATION_TIMEOUT = Duration.ofSeconds(60);

    private final AppiumDriver driver;

    public EvaluationResultPage(AppiumDriver driver) {
        this.driver = driver;
    }

    /**
     * 평가 대기 화면('Scoring')이 나타나는지. 나타나는 즉시 true를 돌려주므로 긴 대기는 실패할 때만 시간이 든다.
     *
     * <p>앱은 제출 뒤 AI 처리 동의를 서버에서 확인한 다음에야 'Scoring'으로 바뀐다. 포화된 CI runner에서는 이 조회가
     * 18초까지 걸려 10초 대기로는 대기 화면을 놓쳤다(LKBUG-7). CI 앱의 API timeout(30초)보다 길게 기다린다.</p>
     */
    public boolean showsWaiting() {
        try {
            new WebDriverWait(driver, WAITING_APPEAR_TIMEOUT)
                    .until(ExpectedConditions.presenceOfElementLocated(Ui.text(WAITING_TITLE)));
            return true;
        } catch (TimeoutException notShown) {
            return false;
        }
    }

    /** 지금 평가 대기 화면('Scoring')인지. 기다리지 않는다. */
    public boolean isWaiting() {
        return !driver.findElements(Ui.text(WAITING_TITLE)).isEmpty();
    }

    /** 대기 화면의 'Keep practising'을 눌러 평가를 둔 채 홈 탭으로 나간다. */
    public HomePage keepPractising() {
        new WebDriverWait(driver, Duration.ofSeconds(10))
                .until(ExpectedConditions.elementToBeClickable(Ui.text(KEEP_PRACTISING)))
                .click();
        return new HomePage(driver).waitUntilLoaded();
    }

    /** 평가가 최종 실패해 실패 안내가 보일 때까지 기다린다. 서버 재시도까지 끝나야 하므로 결과 대기와 같은 시간을 준다. */
    public EvaluationResultPage waitUntilFailure() {
        new WebDriverWait(driver, EVALUATION_TIMEOUT)
                .until(ExpectedConditions.presenceOfElementLocated(Ui.textContaining(driver, FAILURE_TITLE)));
        return this;
    }

    /** 실패 안내 문구가 보이는지. */
    public boolean showsFailureMessage() {
        return !driver.findElements(Ui.textContaining(driver, FAILURE_MESSAGE)).isEmpty();
    }

    /** 실패 화면에 같은 녹음으로 다시 평가하는 버튼('Retry with this recording')이 보이는지. */
    public boolean showsRetryWithRecording() {
        return !driver.findElements(Ui.text(RETRY_RECORDING)).isEmpty();
    }

    /** 결과 화면의 저장 버튼이 저장 상태('Saved')인지. 버튼이 아직 없으면 저장 여부를 읽을 때까지 기다린다. */
    public boolean isSaved() {
        // WebDriverWait는 false를 "아직"으로 보므로 저장 여부 대신 찾은 버튼 글자를 기다린다
        String label = new WebDriverWait(driver, Duration.ofSeconds(10)).until(d -> {
            if (!d.findElements(Ui.text(SAVED)).isEmpty()) {
                return SAVED;
            }
            return d.findElements(Ui.text(SAVE)).isEmpty() ? null : SAVE;
        });
        return SAVED.equals(label);
    }

    /** 저장 버튼을 눌러 저장·해제를 바꾸고, 버튼 글자가 바뀐 상태를 돌려준다. */
    public boolean toggleSaved() {
        boolean before = isSaved();
        driver.findElement(Ui.text(before ? SAVED : SAVE)).click();
        new WebDriverWait(driver, Duration.ofSeconds(10))
                .until(ExpectedConditions.presenceOfElementLocated(Ui.text(before ? SAVE : SAVED)));
        return !before;
    }

    /**
     * 음절 칩을 눌러 발음 가이드 시트를 연다. 칩은 선택된 어절 행에만 펼쳐지므로, 안 보이면 그 음절이 든 어절 행을 먼저 누른다.
     *
     * @param word 음절이 든 표준 발음 어절(어절 행 글자)
     * @param syllable 열 음절
     */
    public GuideSheetPage openGuide(String word, String syllable) {
        By chip = Ui.text(syllable + SYLLABLE_SUFFIX);
        if (driver.findElements(chip).isEmpty()) {
            Ui.scrollIntoView(driver, Ui.textStartingWith(driver, word + ", score"), Ui.Scroll.TOWARD_BOTTOM).click();
        }
        Ui.scrollIntoView(driver, chip, Ui.Scroll.TOWARD_BOTTOM).click();
        return new GuideSheetPage(driver).waitUntilOpen();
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
                scores.put("Accuracy", Integer.parseInt(card.group(3)));
                scores.put("Fluency", Integer.parseInt(card.group(4)));
                scores.put("Full sentence", Integer.parseInt(card.group(5)));
                return scores;
            }
        }
        return Map.of();
    }

    /** 점수 카드 총점 아래의 등급("Excellent", "Good", "Needs work"). 카드나 등급 줄이 없으면 빈 문자열이다. */
    public String grade() {
        for (WebElement text : driver.findElements(Ui.staticTexts(driver))) {
            Matcher card = SCORE_CARD.matcher(Ui.labelOf(driver, text));
            if (card.find()) {
                return card.group(2) == null ? "" : card.group(2);
            }
        }
        return "";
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
