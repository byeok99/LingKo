package com.lingko.e2e.pages;

import com.lingko.e2e.support.Ui;
import io.appium.java_client.AppiumDriver;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

/**
 * 결과 화면에서 음절을 눌러 여는 발음 가이드 시트(guide_sheet.dart). 화면 글자와 요소 찾는 방법은 이 클래스 안에만 둔다.
 *
 * <p>가이드 URL이 영상(.mp4 등)이면 영상 플레이어와 재생·일시정지 버튼을, 이미지면 정지 이미지를 그린다. 영상은 열리면 바로
 * 반복 재생되고, 버튼 tooltip이 재생 중에는 'Pause guide', 멈추면 'Play guide'다. 이미지 자체는 접근성 이름이 없어
 * "영상 버튼이 없고 불러오기 실패 안내('Guide unavailable')도 없음"으로 이미지가 표시됐다고 본다.</p>
 */
public class GuideSheetPage {

    // 가이드 자산 제목(입 모양·혀 위치). 시트가 열렸는지 이 중 하나로 확인한다
    private static final List<String> ASSET_TITLES = List.of("LIPS · FRONT VIEW", "TONGUE · SIDE VIEW");
    private static final String PLAY = "Play guide";
    private static final String PAUSE = "Pause guide";
    private static final String UNAVAILABLE = "Guide unavailable";
    // 영상은 네트워크로 받아 초기화한 뒤에야 버튼이 생기므로 시트 열기보다 넉넉히 기다린다
    private static final Duration VIDEO_READY = Duration.ofSeconds(20);

    private final AppiumDriver driver;

    public GuideSheetPage(AppiumDriver driver) {
        this.driver = driver;
    }

    public GuideSheetPage waitUntilOpen() {
        new WebDriverWait(driver, Duration.ofSeconds(10))
                .until(ExpectedConditions.presenceOfElementLocated(Ui.anyText(driver, ASSET_TITLES)));
        return this;
    }

    /**
     * 시트가 보여 주는 음절. 시트 위쪽에 음절과 로마자가 따로 보이는데, 한 글자 한글 이름을 음절로 읽는다. 없으면 빈 문자열이다.
     */
    public String syllable() {
        return driver.findElements(Ui.staticTexts(driver)).stream()
                .map(element -> Ui.labelOf(driver, element))
                .filter(label -> label.matches("[가-힣]"))
                .findFirst()
                .orElse("");
    }

    /** 시트가 아직 열려 있는지. */
    public boolean isOpen() {
        return !driver.findElements(Ui.anyText(driver, ASSET_TITLES)).isEmpty();
    }

    /** 영상 재생·일시정지 버튼이 있는지. 이미지 가이드면 없다. */
    public boolean hasVideoControl() {
        return !driver.findElements(Ui.text(PLAY)).isEmpty() || !driver.findElements(Ui.text(PAUSE)).isEmpty();
    }

    /** 불러오기 실패 안내('Guide unavailable')가 보이는지. */
    public boolean showsUnavailable() {
        return !driver.findElements(Ui.text(UNAVAILABLE)).isEmpty();
    }

    /** 첫 영상(입 모양)이 초기화돼 재생 중('Pause guide' 버튼)이 될 때까지 기다린다. */
    public GuideSheetPage waitUntilPlaying() {
        new WebDriverWait(driver, VIDEO_READY).until(d -> PAUSE.equals(firstControlLabel()));
        return this;
    }

    /**
     * 첫 영상이 재생 중인지(버튼이 'Pause guide'). 입 모양·혀 위치가 모두 영상이면 버튼이 두 개라,
     * 화면 전체에서 찾으면 다른 영상 상태가 섞이므로 위에 있는 첫 영상의 버튼만 본다.
     */
    public boolean isPlaying() {
        return PAUSE.equals(firstControlLabel());
    }

    /** 첫 영상의 재생·일시정지 버튼을 누르고, 그 버튼이 반대 상태로 바뀔 때까지 기다린다. */
    public GuideSheetPage togglePlayback() {
        String before = firstControlLabel();
        firstControl().click();
        String expected = PAUSE.equals(before) ? PLAY : PAUSE;
        new WebDriverWait(driver, Duration.ofSeconds(10)).until(d -> expected.equals(firstControlLabel()));
        return this;
    }

    private WebElement firstControl() {
        return driver.findElements(Ui.anyText(driver, List.of(PLAY, PAUSE))).stream()
                .min(Comparator.comparingInt(element -> element.getRect().getY()))
                .orElseThrow(() -> new IllegalStateException("영상 재생·일시정지 버튼이 없다"));
    }

    private String firstControlLabel() {
        List<WebElement> controls = driver.findElements(Ui.anyText(driver, List.of(PLAY, PAUSE)));
        return controls.isEmpty() ? "" : Ui.labelOf(driver, firstControl());
    }
}
