package com.lingko.e2e.pages;

import com.lingko.e2e.support.Ui;
import io.appium.java_client.AppiumDriver;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

/** 연습 화면. 화면 글자와 요소 찾는 방법은 이 클래스 안에만 둔다. */
public class PracticePage {

    // 화면 맨 위 제목. 입력칸을 화면 안으로 가져올 때 스크롤 기준으로 쓴다
    private static final String SCREEN_TITLE = "Practice";
    // 평가 기회가 0이면 같은 버튼이 'No practices left'로 바뀌므로, 이 글자를 기다리는 테스트는 기회가 있어야 한다
    private static final String RECORD_BUTTON = "Record";
    // 평가 기회가 0이면 Record 버튼이 이 글자로 바뀌고 비활성이 된다(앱 practice_screen.dart quotaExhausted)
    private static final String NO_PRACTICES_LEFT = "No practices left";
    // 녹음 중 가운데 멈춤 버튼의 접근성 label. 화면 글자는 'Stop'이지만 label은 이 값이다
    private static final String STOP_AND_ANALYZE = "Stop and analyze";
    // 녹음 중 왼쪽 취소 버튼의 접근성 label. 화면 글자는 'Cancel'이다
    private static final String CANCEL_RECORDING = "Cancel recording";
    // 녹음 중 오른쪽 다시 녹음 버튼. 화면 글자와 접근성 label이 같다
    private static final String RESTART_RECORDING = "Restart";
    // 녹음 경과 시간 원형 표시의 접근성 label 앞부분과 전체 형식(앱 _RecordingView)
    private static final String RECORDING_DURATION = "Recording duration";
    private static final Pattern RECORDING_DURATION_LABEL =
            Pattern.compile("Recording duration (\\d+) minutes (\\d+) seconds");
    // 앱 practice_screen.dart의 마이크 권한 거부 안내 문구
    private static final String MICROPHONE_DENIED_MESSAGE =
            "Microphone access is required. Allow access in device settings, then retry.";
    // 녹음이 남아 있을 때(평가 실패·동의 거절) Record 자리에 보이는 버튼
    private static final String RETRY_WITH_RECORDING = "Retry with this recording";
    // 준비가 끝나면 입력칸 아래에 표준 발음 영역이 생긴다. 접근성 트리에서는 입력칸 label에 합쳐져 보인다
    private static final String STANDARD_PRONUNCIATION = "STANDARD PRONUNCIATION";
    // 앱 practice_screen.dart의 자유 문장 길이 초과 안내 앞부분
    private static final String LENGTH_LIMIT_MESSAGE = "Sentences can be up to 100 characters";
    // 앱 practice_screen.dart의 서버 준비 실패 안내 앞부분
    private static final String PREPARE_FAILURE_MESSAGE = "We could not prepare this sentence";
    // 앱 준비 지연 0.7초에 요청·화면 갱신 여유를 더한 값
    private static final Duration PREPARATION_DELAY_MARGIN = Duration.ofMillis(2000);

    // 녹음 버튼을 누른 뒤 녹음 화면이 뜨기를 처음 기다리는 시간. 이 안에 안 뜨면 탭이 먹히지 않았는지 보고 한 번 더 누른다
    private static final Duration FIRST_RECORD_TAP_WAIT = Duration.ofSeconds(15);

    private final AppiumDriver driver;
    private final WebDriverWait wait;

    public PracticePage(AppiumDriver driver) {
        this.driver = driver;
        this.wait = new WebDriverWait(driver, Duration.ofSeconds(30));
    }

    /** 문장의 발음 준비가 끝나야 녹음 버튼이 그려지므로 버튼이 보이면 도착으로 본다. */
    public PracticePage waitUntilLoaded() {
        wait.until(ExpectedConditions.visibilityOfElementLocated(Ui.text(RECORD_BUTTON)));
        return this;
    }

    /** 자유 문장으로 들어오면 아직 준비된 문장이 없어 녹음 버튼이 없다. 입력칸이 보이면 도착으로 본다. */
    public PracticePage waitUntilInputReady() {
        wait.until(ExpectedConditions.visibilityOfElementLocated(Ui.textInput(driver)));
        return this;
    }

    /**
     * 입력칸을 비우고 문장을 입력한다. 앱은 입력이 0.7초 멈추면 서버에 발음 준비를 요청하므로,
     * 결과 확인은 {@link #waitUntilPrepared()}나 {@link #showsLengthLimitMessage()}로 기다려서 한다.
     * 앱이 지우지 않는 문장(한글·공백)만 넣는다. 입력이 조용히 무시되면 뒤 검증이 엉뚱한 이유로 실패하므로 결과를 바로 확인한다.
     */
    public PracticePage typeSentence(String sentence) {
        String typed = typeRaw(sentence).inputText();
        if (!sentence.equals(typed)) {
            // 키보드가 막 올라오는 중이면 입력이 통째로 사라질 때가 있다(CI 야간 회귀 TC-029: 키보드는 떴는데 입력칸이 빔).
            // 앱이 지우지 않는 문장만 넣으므로 다르면 입력 경합으로 보고 한 번 다시 넣는다
            typed = typeRaw(sentence).inputText();
        }
        if (!sentence.equals(typed)) {
            throw new IllegalStateException("입력칸에 문장이 그대로 들어가지 않았다. 기대 " + sentence.length()
                    + "자, 실제 " + typed.length() + "자: " + typed);
        }
        return this;
    }

    /**
     * 입력칸을 비우고 글자를 넣되 결과는 확인하지 않는다. 문장부호처럼 앱이 입력 즉시 지우는 글자를 넣을 때 쓰고,
     * 남은 내용은 {@link #inputText()}로 따로 확인한다.
     */
    public PracticePage typeRaw(String text) {
        // 앞 단계에서 녹음 버튼까지 내려갔으면 입력칸이 화면 위로 밀려나 입력이 닿지 않으므로 맨 위로 올린다
        Ui.scrollIntoView(driver, Ui.text(SCREEN_TITLE), Ui.Scroll.TOWARD_TOP);
        WebElement input = driver.findElement(Ui.textInput(driver));
        input.click();
        input.clear();
        input.sendKeys(text);
        return this;
    }

    /** 입력칸에 지금 남아 있는 글자. 비어 있으면 빈 문자열이다(placeholder는 포함하지 않는다). */
    public String inputText() {
        return Ui.inputValue(driver, driver.findElement(Ui.textInput(driver)));
    }

    /**
     * 앱이 발음 준비를 요청하는 지연(0.7초)이 확실히 지날 때까지 기다린다.
     * "준비가 시작되지 않는다"처럼 무언가가 나타나지 않음을 확인하려면 조건으로 기다릴 수 없어 고정 시간을 둔다.
     */
    public PracticePage waitPastPreparationDelay() {
        try {
            Thread.sleep(PREPARATION_DELAY_MARGIN.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("준비 지연 대기가 중단됐다", e);
        }
        return this;
    }

    /** 입력 관련 오류 안내(준비 실패, 길이 초과)가 지금 보이는지. 기다리지 않고 현재 상태만 본다. */
    public boolean showsAnyInputError() {
        return !driver.findElements(Ui.textContaining(driver, PREPARE_FAILURE_MESSAGE)).isEmpty()
                || !driver.findElements(Ui.textContaining(driver, LENGTH_LIMIT_MESSAGE)).isEmpty();
    }

    /**
     * 서버가 표준 발음을 준비해 녹음할 수 있는 상태가 될 때까지 기다린다. 시간 안에 안 되면 실패한다.
     * 긴 문장은 입력칸·표준 발음 영역이 커지고 키보드도 떠 있어 녹음 버튼이 화면 밖에 있으므로 버튼까지 스크롤한다.
     * Flutter는 화면 밖 요소를 접근성 트리에서 빼므로, 스크롤하기 전에 버튼 존재를 기다리면 찾지 못한다.
     * Appium hideKeyboard는 쓰지 않는다. 키보드를 내리면 Flutter 입력칸 포커스 연결이 끊겨 다시 눌러도
     * 입력·지우기가 무시되는 것을 확인했다(자유 문장 100자 TC 작업 중). 키보드를 둔 채 스크롤해도 버튼까지 닿는다.
     */
    public PracticePage waitUntilPrepared() {
        wait.until(ExpectedConditions.presenceOfElementLocated(Ui.textContaining(driver, STANDARD_PRONUNCIATION)));
        Ui.scrollIntoView(driver, Ui.text(RECORD_BUTTON), Ui.Scroll.TOWARD_BOTTOM);
        return this;
    }

    /**
     * 평가 기회가 0일 때 Record 자리에 보이는 'No practices left' 버튼을 기다려 돌려준다.
     * 표준 발음이 준비된 뒤에 버튼이 그려지므로 준비를 먼저 기다리고, 키보드에 가려질 수 있어 버튼까지 스크롤한다.
     * 기회가 남아 있으면 같은 자리에 'Record'가 보여 시간 안에 찾지 못하고 실패한다.
     */
    public WebElement waitForNoPracticesLeftButton() {
        wait.until(ExpectedConditions.presenceOfElementLocated(Ui.textContaining(driver, STANDARD_PRONUNCIATION)));
        return Ui.scrollIntoView(driver, Ui.text(NO_PRACTICES_LEFT), Ui.Scroll.TOWARD_BOTTOM);
    }

    /** 길이 초과 안내가 나타나는지. 앱은 이 경우 서버에 보내지 않으므로 바로 표시된다. */
    public boolean showsLengthLimitMessage() {
        try {
            wait.until(ExpectedConditions.presenceOfElementLocated(Ui.textContaining(driver, LENGTH_LIMIT_MESSAGE)));
            return true;
        } catch (TimeoutException notShown) {
            return false;
        }
    }

    /** 표준 발음 영역이 지금 있는지. 준비되지 않은 문장은 표준 발음이 없어야 하므로 기다리지 않고 현재 상태만 본다. */
    public boolean showsStandardPronunciation() {
        return !driver.findElements(Ui.textContaining(driver, STANDARD_PRONUNCIATION)).isEmpty();
    }

    /** 표준 발음 영역에 보이는 발음 글자. 영역이 없으면 빈 문자열이다. */
    public String standardPronunciation() {
        return pronunciationCardLine(1);
    }

    /**
     * 표준 발음 영역에서 발음 바로 아래 줄에 보이는 로마자 발음. 영역이 없으면 빈 문자열이다.
     * 표준 발음과 같은 준비 결과로 함께 그려지므로, {@link #waitForStandardPronunciation(String)} 뒤에 읽으면 같은 문장의 값이다.
     * 서버가 로마자를 주지 않으면 앱이 이 줄을 그리지 않아 다른 글자가 올 수 있으니, 호출자는 기대값과 정확히 비교한다.
     */
    public String romanizedPronunciation() {
        return pronunciationCardLine(2);
    }

    /**
     * 표준 발음 영역 제목에서 offset만큼 아래 줄. 줄이 없으면 빈 문자열이다.
     * 접근성 트리에서 이 영역은 다른 글자와 한 label로 합쳐지고 줄바꿈으로 구분되므로, 제목 줄을 기준으로 위치를 센다.
     */
    private String pronunciationCardLine(int offset) {
        for (WebElement element : driver.findElements(Ui.textContaining(driver, STANDARD_PRONUNCIATION))) {
            List<String> lines = List.of(Ui.labelOf(driver, element).split("\n"));
            int title = lines.indexOf(STANDARD_PRONUNCIATION);
            if (title >= 0 && title + offset < lines.size()) {
                return lines.get(title + offset).trim();
            }
        }
        return "";
    }

    /**
     * 표준 발음이 expected가 될 때까지 기다린 뒤 화면 값을 돌려준다. 시간 안에 안 바뀌면 마지막으로 본 값을 돌려주므로
     * 호출자는 반환값을 expected와 비교해 판정하고, 실패 메시지에 실제 값을 남긴다.
     * 같은 화면에서 문장을 바꾸면 새 결과가 올 때까지 앞 문장 발음이 남아 있어, 영역이 보이는 것만으로는 새 결과인지 알 수 없다.
     */
    public String waitForStandardPronunciation(String expected) {
        try {
            wait.until(d -> {
                try {
                    return expected.equals(standardPronunciation());
                } catch (StaleElementReferenceException redrawn) {
                    // 결과가 바뀌며 영역을 다시 그리는 중이다. 다음 확인에서 새 요소를 찾는다
                    return false;
                }
            });
        } catch (TimeoutException notChanged) {
            // 판정은 호출자의 assert가 맡는다
        }
        return standardPronunciation();
    }

    /**
     * 녹음을 시작하고 recordFor만큼 말한 뒤 "Stop and analyze"로 멈춰 평가를 요청한다.
     * 앱은 멈추는 즉시 평가 전송을 시작하므로, 이 메서드가 끝나면 AI 처리 동의 화면이나 평가 진행 화면이 뜬다.
     * 마이크 권한은 호출 전에 {@code Simulator.setMicrophoneAllowed(true)}로 허용해 둔다(권한 팝업은 다루지 않는다).
     */
    public PracticePage recordAndRequestEvaluation(Duration recordFor) {
        WebElement stop = tapRecordUntilRecording();
        try {
            // 녹음 길이가 0에 가까우면 평가 전에 녹음 오류로 끝날 수 있어 잠시 녹음한다
            Thread.sleep(recordFor.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("녹음 대기가 중단됐다", e);
        }
        stop.click();
        return this;
    }

    /**
     * 표준 발음 준비를 기다린 뒤 녹음 버튼을 누른다. 녹음이 실제로 시작됐는지는 확인하지 않는다.
     * 마이크 권한이 없으면 앱은 녹음 대신 권한 안내를 띄우므로, 결과는 {@link #waitUntilRecording()}이나
     * {@link #showsMicrophoneDeniedMessage()}로 따로 확인한다.
     */
    public PracticePage tapRecord() {
        waitUntilPrepared();
        driver.findElement(Ui.text(RECORD_BUTTON)).click();
        return this;
    }

    /**
     * 녹음 버튼을 누르고 녹음이 시작될 때까지 기다려 멈춤 버튼을 돌려준다. 녹음이 시작되지 않았는데 녹음 버튼이 그대로 있으면
     * 탭이 먹히지 않은 것으로 보고 한 번 더 누른다(CI 야간 회귀 TC-033: 포화된 runner에서 탭 뒤에도 'Record'가 그대로 남음).
     * 녹음 화면으로 바뀐 뒤에는 녹음 버튼이 없으므로 두 번 눌러 녹음이 다시 시작되지는 않는다.
     */
    public PracticePage tapRecordAndWaitUntilRecording() {
        tapRecordUntilRecording();
        return this;
    }

    private WebElement tapRecordUntilRecording() {
        tapRecord();
        try {
            return new WebDriverWait(driver, FIRST_RECORD_TAP_WAIT)
                    .until(ExpectedConditions.elementToBeClickable(Ui.text(STOP_AND_ANALYZE)));
        } catch (TimeoutException notStarted) {
            List<WebElement> record = driver.findElements(Ui.text(RECORD_BUTTON));
            if (!record.isEmpty() && record.get(0).isDisplayed()) {
                record.get(0).click();
            }
            return waitUntilRecording();
        }
    }

    /** 녹음 화면의 멈춤 버튼이 누를 수 있게 될 때까지 기다려 돌려준다. 시간 안에 녹음이 시작되지 않으면 실패한다. */
    public WebElement waitUntilRecording() {
        return wait.until(ExpectedConditions.elementToBeClickable(Ui.text(STOP_AND_ANALYZE)));
    }

    /** 녹음 중 오른쪽 'Restart' 버튼으로 지금까지의 녹음을 버리고 처음부터 다시 녹음한다. */
    public PracticePage restartRecording() {
        driver.findElement(Ui.text(RESTART_RECORDING)).click();
        return this;
    }

    /**
     * 녹음 화면의 경과 시간(초). 녹음 화면이 아니면 -1이다.
     * 화면의 "0:03"은 접근성 트리에서 "Recording duration 0 minutes 03 seconds" label로 보이므로 그 값을 읽는다.
     */
    public int recordingSeconds() {
        for (WebElement element : driver.findElements(Ui.textContaining(driver, RECORDING_DURATION))) {
            Matcher matcher = RECORDING_DURATION_LABEL.matcher(Ui.labelOf(driver, element));
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1)) * 60 + Integer.parseInt(matcher.group(2));
            }
        }
        return -1;
    }

    /** 경과 시간이 atLeast초 이상이 될 때까지 기다려 그 값을 돌려준다. 시간 안에 안 되면 실패한다. */
    public int waitUntilRecordingSeconds(int atLeast) {
        return wait.until(d -> {
            try {
                int seconds = recordingSeconds();
                return seconds >= atLeast ? seconds : null;
            } catch (StaleElementReferenceException redrawn) {
                // 경과 시간은 0.1초마다 다시 그려지므로 읽는 사이에 요소가 바뀔 수 있다. 다음 확인에서 다시 읽는다
                return null;
            }
        });
    }

    /**
     * 사용자가 아무것도 누르지 않은 채 녹음 화면이 닫힐 때까지 기다리고, 닫히기 전 마지막으로 본 경과 시간(초)을 돌려준다.
     * 시간 안에 닫히지 않으면 실패한다. 반환값은 표시 갱신(0.1초)보다 느린 조회 간격 때문에 실제 종료 시각보다 조금 이를 수 있다.
     */
    public int waitUntilRecordingEnds() {
        int[] lastSeen = {-1};
        wait.until(d -> {
            try {
                int seconds = recordingSeconds();
                if (seconds < 0) {
                    return true;
                }
                lastSeen[0] = seconds;
                return false;
            } catch (StaleElementReferenceException redrawn) {
                // 0.1초마다 다시 그려지는 중이다. 다음 확인에서 다시 읽는다
                return false;
            }
        });
        return lastSeen[0];
    }

    /** 녹음 중 왼쪽 'Cancel' 버튼으로 녹음을 취소한다. 앱은 녹음 파일을 지우고 평가를 보내지 않는다. */
    public PracticePage cancelRecording() {
        driver.findElement(Ui.text(CANCEL_RECORDING)).click();
        return this;
    }

    /**
     * 녹음 시작 전 상태로 돌아왔는지. 녹음 화면이 닫히고, 녹음이 남지 않아 'Retry with this recording' 대신
     * 'Record' 버튼이 보여야 한다. 시간 안에 Record가 안 보이면 false다.
     */
    public boolean isBackBeforeRecording() {
        try {
            wait.until(ExpectedConditions.presenceOfElementLocated(Ui.text(RECORD_BUTTON)));
        } catch (TimeoutException notShown) {
            return false;
        }
        return !isRecording() && driver.findElements(Ui.text(RETRY_WITH_RECORDING)).isEmpty();
    }

    /** 지금 녹음 중인지. 녹음이 시작되지 않아야 하는 경우를 확인하므로 기다리지 않는다. */
    public boolean isRecording() {
        return !driver.findElements(Ui.text(STOP_AND_ANALYZE)).isEmpty();
    }

    /** 마이크 권한 거부 안내가 나타나는지. 시간 안에 안 보이면 false다. */
    public boolean showsMicrophoneDeniedMessage() {
        try {
            wait.until(ExpectedConditions.presenceOfElementLocated(Ui.textContaining(driver, MICROPHONE_DENIED_MESSAGE)));
            return true;
        } catch (TimeoutException notShown) {
            return false;
        }
    }

    /**
     * 평가를 보내지 않고 돌아왔을 때의 연습 화면인지. 앱은 동의 거절 시 녹음을 지우지 않고 보존하므로
     * 'Record' 대신 'Retry with this recording' 버튼이 보인다. 시간 안에 안 보이면 false다.
     */
    public boolean showsKeptRecording() {
        try {
            wait.until(ExpectedConditions.presenceOfElementLocated(Ui.text(RETRY_WITH_RECORDING)));
            return true;
        } catch (TimeoutException notShown) {
            return false;
        }
    }

    /** 녹음 버튼이 지금 있는지. 준비되지 않은 문장은 녹음할 수 없어야 하므로 기다리지 않고 현재 상태만 본다. */
    public boolean canRecord() {
        return !driver.findElements(Ui.text(RECORD_BUTTON)).isEmpty();
    }

    /** 연습 문장은 화면 글자가 아니라 입력칸 값으로 보인다. 앱이 문장부호·기호를 빼고 넣는다는 점에 주의한다. */
    public boolean showsSentence(String sentence) {
        return !driver.findElements(Ui.inputContaining(driver, sentence)).isEmpty();
    }
}
