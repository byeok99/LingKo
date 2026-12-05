// 파일 의도: 실제 평가 기록을 독립 탭에서 조회하고 문장 전체 재연습을 연결한다.

import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';

import '../api/evaluation_api.dart';
import '../app/app_theme.dart';
import '../app/app_palette.dart';
import '../models/auth_session.dart';
import '../models/practice_history.dart';
import '../models/practice_result.dart';
import '../models/practice_sentence.dart';
import '../models/practice_summary.dart';
import '../services/app_auth_service.dart';
import '../services/banner_ad_service.dart';
import '../widgets/inline_banner_ad.dart';
import '../widgets/score_card.dart';
import '../widgets/shared_widgets.dart';
import '../widgets/romanized_pronunciation.dart';
import '../widgets/word_syllable_explorer.dart';

/// 인증된 사용자의 평가 기록을 불러와 상세 확인과 문장 재연습을 연결한다.
class ReviewScreen extends StatefulWidget {
  const ReviewScreen({
    super.key,
    required this.evaluationApi,
    required this.authService,
    required this.session,
    required this.onRetryPractice,
    required this.onSessionExpired,
    required this.bannerAdService,
  });

  final EvaluationApi evaluationApi;
  final AppAuthService authService;
  final AuthSession session;
  final ValueChanged<PracticeSentence> onRetryPractice;
  final VoidCallback onSessionExpired;
  final AppBannerAdService bannerAdService;

  @override
  State<ReviewScreen> createState() => _ReviewScreenState();
}

class _ReviewScreenState extends State<ReviewScreen> {
  PracticeHistory? history;

  /// 서버 평균 점수 요약. null이면 아직 못 받았거나 조회에 실패한 것이며, 이때는 평균 카드만 숨긴다.
  PracticeSummary? summary;
  bool isLoading = true;
  String? errorText;

  @override
  void initState() {
    super.initState();
    loadHistory();
  }

  /// 기록 목록과 평균 요약을 함께 다시 불러온다. 당겨서 새로고침도 이 함수를 쓴다.
  Future<void> loadHistory() async {
    await Future.wait([_loadHistoryItems(), _loadSummary()]);
  }

  /// 평균 요약은 부가 정보라 실패해도 기록 목록·오류 안내를 바꾸지 않고 평균 카드만 숨긴다.
  /// 세션 만료는 기록 목록 조회가 같은 이유로 처리하므로 여기서는 따로 알리지 않는다.
  Future<void> _loadSummary() async {
    try {
      final nextSummary = await widget.authService.runAuthenticated(
        (accessToken) =>
            widget.evaluationApi.fetchSummary(accessToken: accessToken),
      );
      if (mounted) {
        setState(() => summary = nextSummary);
      }
    } catch (_) {
      if (mounted) {
        setState(() => summary = null);
      }
    }
  }

  Future<void> _loadHistoryItems() async {
    setState(() {
      isLoading = true;
      errorText = null;
    });
    try {
      final nextHistory = await widget.authService.runAuthenticated(
        (accessToken) =>
            widget.evaluationApi.fetchHistory(accessToken: accessToken),
      );
      if (mounted) {
        setState(() => history = nextHistory);
      }
    } on AuthSessionExpiredException {
      widget.onSessionExpired();
    } catch (_) {
      if (mounted) {
        setState(() {
          errorText =
              'Practice history could not be loaded. Check your connection and try again.';
        });
      }
    } finally {
      if (mounted) {
        setState(() => isLoading = false);
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final items = history?.items ?? const <PracticeHistoryItem>[];
    return RefreshIndicator(
      onRefresh: loadHistory,
      child: ListView(
        padding: const EdgeInsets.fromLTRB(18, 16, 18, 22),
        children: [
          const TopBar(title: 'Review'),
          const SizedBox(height: 10),
          if (isLoading && history == null)
            const StatePanel(
              icon: Icons.history,
              title: 'Loading practice history',
              isLoading: true,
            )
          else if (errorText != null && history == null)
            StatePanel(
              icon: Icons.wifi_off_outlined,
              title: 'History is unavailable',
              message: errorText,
              actionLabel: 'Retry',
              onAction: loadHistory,
            )
          else if (items.isEmpty)
            const StatePanel(
              icon: Icons.history_toggle_off,
              title: 'No practice history yet',
              message: 'Complete a pronunciation evaluation to see it here.',
            )
          else ...[
            if (summary != null && summary!.totalPractices > 0) ...[
              _AverageScoreCard(summary: summary!),
              const SizedBox(height: 12),
            ],
            _ReviewSummary(history: history!),
            if (widget.bannerAdService.isConfiguredFor(
              AppBannerPlacement.review,
            )) ...[
              const SizedBox(height: 16),
              InlineBannerAd(
                key: const ValueKey('review-banner-ad'),
                service: widget.bannerAdService,
                placement: AppBannerPlacement.review,
              ),
              const SizedBox(height: 20),
            ] else
              const SizedBox(height: 24),
            const SectionHeader(title: 'Recent history'),
            const SizedBox(height: 10),
            // 기록을 카드 하나로 묶고 행은 구분선으로만 나눈다. 행마다 카드를 두면
            // 목록이 아니라 카드 더미로 보여 훑기 어렵다.
            AppCard(
              padding: EdgeInsets.zero,
              child: Column(
                children: [
                  for (var index = 0; index < items.length; index++)
                    _ReviewHistoryCard(
                      item: items[index],
                      showDivider: index != items.length - 1,
                      onRetryPractice: widget.onRetryPractice,
                    ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }
}

/// 전체 기록 평균 점수 카드. 서버 집계(전체 평균·연습 횟수·지난주 대비·세부 평균)를 보여 준다.
///
/// 아래 "Your progress" 카드는 받아 온 최근 기록만으로 그린 추이라, 기록이 많은 사용자의 전체 평균은 여기서만 정확하다.
/// 지난주 대비는 최근 7일과 직전 7일에 모두 기록이 있을 때만 보인다. 세부 평균이 없으면 '—'로 둔다(0으로 그리지 않음).
class _AverageScoreCard extends StatelessWidget {
  const _AverageScoreCard({required this.summary});

  final PracticeSummary summary;

  @override
  Widget build(BuildContext context) {
    final average = summary.averageScore;
    final change = summary.weeklyChange;
    final tries = summary.totalPractices;
    return Semantics(
      container: true,
      label: _semanticsLabel(),
      excludeSemantics: true,
      child: AppCard(
        key: const ValueKey('review-average-card'),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            EyebrowLabel(
              'Your average · $tries ${tries == 1 ? 'try' : 'tries'}',
            ),
            const SizedBox(height: 8),
            Row(
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                Text(
                  average == null ? '—' : '$average',
                  style: TextStyle(
                    color:
                        average == null
                            ? context.palette.textMuted
                            : scoreColor(context, average),
                    fontSize: 40,
                    height: 1,
                    fontWeight: FontWeight.w900,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                ),
                const SizedBox(width: 12),
                if (change != null)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 4),
                    child: Text(
                      _changeText(change),
                      key: const ValueKey('review-average-change'),
                      style: TextStyle(
                        color:
                            change > 0
                                ? context.palette.success
                                : change < 0
                                ? context.palette.error
                                : context.palette.textSecondary,
                        fontSize: 13,
                        fontWeight: FontWeight.w800,
                      ),
                    ),
                  ),
              ],
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                _AverageMetric(
                  label: 'Accuracy',
                  score: summary.averageAccuracy,
                ),
                _AverageMetric(label: 'Fluency', score: summary.averageFluency),
                _AverageMetric(
                  label: 'Full sentence',
                  score: summary.averageCompleteness,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  static String _changeText(int change) {
    if (change == 0) {
      return 'Same as last week';
    }
    return change > 0
        ? '▲ +$change vs last week'
        : '▼ ${change.abs()} vs last week';
  }

  // 화면의 숫자·화살표를 스크린리더가 한 문장으로 읽게 한다. 없는 값은 'unavailable'로 읽는다
  String _semanticsLabel() {
    String score(int? value) => value == null ? 'unavailable' : '$value';
    final change = summary.weeklyChange;
    final changeText =
        change == null
            ? ''
            : change == 0
            ? ' Same as last week.'
            : change > 0
            ? ' Up $change from last week.'
            : ' Down ${change.abs()} from last week.';
    final tries = summary.totalPractices;
    return 'Average score ${score(summary.averageScore)} across $tries '
        '${tries == 1 ? 'try' : 'tries'}.$changeText '
        'Accuracy ${score(summary.averageAccuracy)}, '
        'Fluency ${score(summary.averageFluency)}, '
        'Full sentence ${score(summary.averageCompleteness)}.';
  }
}

/// 평균 카드 아래 세부 평균 한 칸. 값이 없으면 '—'.
class _AverageMetric extends StatelessWidget {
  const _AverageMetric({required this.label, required this.score});

  final String label;
  final int? score;

  @override
  Widget build(BuildContext context) {
    final value = score;
    return Expanded(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: TextStyle(
              color: context.palette.textSecondary,
              fontSize: 11,
              fontWeight: FontWeight.w700,
            ),
          ),
          const SizedBox(height: 2),
          Text(
            value == null ? '—' : '$value',
            style: TextStyle(
              color:
                  value == null
                      ? context.palette.textMuted
                      : scoreColor(context, value),
              fontSize: 16,
              fontWeight: FontWeight.w900,
            ),
          ),
        ],
      ),
    );
  }
}

class _ReviewSummary extends StatelessWidget {
  const _ReviewSummary({required this.history});

  final PracticeHistory history;

  @override
  Widget build(BuildContext context) {
    final scores = recentTrendScores(history.items);
    final average =
        scores.isEmpty
            ? null
            : scores.reduce((left, right) => left + right) ~/ scores.length;
    final latestScore = scores.isEmpty ? null : scores.last;
    return AppCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: EyebrowLabel(
                  'Your progress · Last ${scores.length} '
                  '${scores.length == 1 ? 'try' : 'tries'}',
                ),
              ),
              Column(
                crossAxisAlignment: CrossAxisAlignment.end,
                children: [
                  Text(
                    'Latest score',
                    style: TextStyle(
                      color: context.palette.textSecondary,
                      fontSize: 10,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  Text(
                    '${latestScore ?? '—'}',
                    style: TextStyle(
                      color:
                          latestScore == null
                              ? context.palette.textMuted
                              : scoreColor(context, latestScore),
                      fontSize: 14,
                      fontWeight: FontWeight.w900,
                    ),
                  ),
                ],
              ),
            ],
          ),
          const SizedBox(height: 12),
          Semantics(
            label:
                'Recent scores ${scores.join(', ')}, recent average ${average ?? 'unavailable'}, latest score ${latestScore ?? 'unavailable'}',
            child: SizedBox(
              height: 118,
              width: double.infinity,
              child: CustomPaint(
                painter: _TrendPainter(scores, context.palette),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// 최신순 API 응답에서 최근 점수만 선택한 뒤 그래프의 시간축에 맞게 오래된 순으로 반환한다.
List<int> recentTrendScores(
  List<PracticeHistoryItem> newestFirstItems, {
  int maxPoints = 7,
}) {
  if (maxPoints <= 0 || newestFirstItems.isEmpty) {
    return const [];
  }

  return newestFirstItems
      .take(maxPoints)
      .map((item) => item.overallScore)
      .toList(growable: false)
      .reversed
      .toList(growable: false);
}

class _ReviewHistoryCard extends StatelessWidget {
  const _ReviewHistoryCard({
    required this.item,
    required this.onRetryPractice,
    this.showDivider = false,
  });

  final PracticeHistoryItem item;
  final ValueChanged<PracticeSentence> onRetryPractice;
  final bool showDivider;

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: ValueKey('review-history-card-${item.evaluationLogId}'),
        onTap: () => _showHistoryDetail(context, item, onRetryPractice),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 13),
          decoration: BoxDecoration(
            border:
                showDivider
                    ? Border(
                      bottom: BorderSide(color: context.palette.lineSubtle),
                    )
                    : null,
          ),
          child: Row(
            children: [
              // 점수를 배지로 왼쪽에 고정해 목록을 세로로 훑을 때 숫자만 따라가게 한다.
              Container(
                width: 46,
                height: 46,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  color: scoreSoftColor(context, item.overallScore),
                  // 도안은 정사각 46px에 border-radius:50%다. 원형으로 두면
                  // 숫자만 세로로 훑을 때 시선이 모서리에 걸리지 않는다.
                  shape: BoxShape.circle,
                ),
                child: Text(
                  '${item.overallScore}',
                  style: TextStyle(
                    color: scoreColor(context, item.overallScore),
                    fontSize: 16,
                    height: 1,
                    fontWeight: FontWeight.w900,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      item.originalText,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: context.palette.textPrimary,
                        fontSize: 16,
                        fontWeight: FontWeight.w700,
                        letterSpacing: -0.32,
                      ),
                    ),
                    if (item.romanizedPronunciation.trim().isNotEmpty) ...[
                      const SizedBox(height: 4),
                      RomanizationText(
                        item.romanizedPronunciation,
                        fontSize: 10.5,
                      ),
                    ],
                    if (item.createdAt != null) ...[
                      const SizedBox(height: 5),
                      Text(
                        _dateLabel(item.createdAt!),
                        style: TextStyle(
                          color: context.palette.textMuted,
                          fontSize: 11.5,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              const SizedBox(width: 8),
              Icon(
                Icons.chevron_right_rounded,
                size: 20,
                color: context.palette.textMuted,
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _TrendPainter extends CustomPainter {
  _TrendPainter(this.scores, this.palette);

  /// Canvas에는 BuildContext가 없으므로 그릴 때 쓸 색을 미리 받아 둔다.
  final AppPalette palette;

  final List<int> scores;

  @override
  void paint(Canvas canvas, Size size) {
    final gridPaint =
        Paint()
          ..color = palette.border
          ..strokeWidth = 1;
    final linePaint =
        Paint()
          ..color = palette.primary
          ..strokeWidth = 3
          ..style = PaintingStyle.stroke
          ..strokeCap = StrokeCap.round
          ..strokeJoin = StrokeJoin.round;
    final dotPaint =
        Paint()
          ..color = palette.primary
          ..style = PaintingStyle.fill;

    const chartTop = 14.0;
    final chartBottom = size.height - 18;
    canvas.drawLine(
      Offset(0, chartBottom),
      Offset(size.width, chartBottom),
      gridPaint,
    );
    canvas.drawLine(
      Offset(0, chartTop + (chartBottom - chartTop) / 2),
      Offset(size.width, chartTop + (chartBottom - chartTop) / 2),
      gridPaint,
    );
    if (scores.isEmpty) {
      return;
    }
    final points = <Offset>[
      for (var index = 0; index < scores.length; index++)
        Offset(
          scores.length == 1
              ? size.width / 2
              : size.width * index / (scores.length - 1),
          chartBottom -
              (chartBottom - chartTop) * scores[index].clamp(0, 100) / 100,
        ),
    ];
    final path = Path()..moveTo(points.first.dx, points.first.dy);
    for (final point in points.skip(1)) {
      path.lineTo(point.dx, point.dy);
    }
    canvas.drawPath(path, linePaint);
    for (var index = 0; index < points.length; index++) {
      final point = points[index];
      canvas.drawCircle(point, 4, dotPaint);
      final label = TextPainter(
        text: TextSpan(
          text: '${scores[index]}',
          style: TextStyle(
            color: palette.textSecondary,
            fontSize: 10,
            fontWeight: FontWeight.w800,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      label.paint(
        canvas,
        Offset(
          (point.dx - label.width / 2).clamp(0, size.width - label.width),
          (point.dy - 17).clamp(0, chartBottom - label.height),
        ),
      );
    }
  }

  @override
  bool shouldRepaint(covariant _TrendPainter oldDelegate) {
    return !listEquals(oldDelegate.scores, scores);
  }
}

void _showHistoryDetail(
  BuildContext context,
  PracticeHistoryItem item,
  ValueChanged<PracticeSentence> onRetryPractice,
) {
  showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    backgroundColor: context.palette.card,
    shape: const RoundedRectangleBorder(
      borderRadius: BorderRadius.vertical(
        top: Radius.circular(AppSizes.radiusLarge),
      ),
    ),
    builder:
        (context) =>
            _HistoryDetailSheet(item: item, onRetryPractice: onRetryPractice),
  );
}

class _HistoryDetailSheet extends StatelessWidget {
  const _HistoryDetailSheet({
    required this.item,
    required this.onRetryPractice,
  });

  final PracticeHistoryItem item;
  final ValueChanged<PracticeSentence> onRetryPractice;

  @override
  Widget build(BuildContext context) {
    return SafeArea(
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(
          AppSpacing.xl,
          AppSpacing.md,
          AppSpacing.xl,
          AppSpacing.xxl,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Center(
              child: Container(
                width: 42,
                height: 4,
                decoration: BoxDecoration(
                  color: context.palette.border,
                  borderRadius: BorderRadius.circular(AppSizes.pillRadius),
                ),
              ),
            ),
            const SizedBox(height: AppSpacing.xl),
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        item.originalText,
                        style: Theme.of(context).textTheme.headlineMedium,
                      ),
                      if (item.createdAt != null) ...[
                        const SizedBox(height: AppSpacing.xs),
                        Text(
                          _dateLabel(item.createdAt!),
                          style: Theme.of(context).textTheme.bodyMedium,
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(width: AppSpacing.lg),
                Container(
                  width: 58,
                  height: 58,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    color: scoreSoftColor(context, item.overallScore),
                    shape: BoxShape.circle,
                  ),
                  child: Text(
                    '${item.overallScore}',
                    style: TextStyle(
                      color: scoreColor(context, item.overallScore),
                      fontSize: 20,
                      fontWeight: FontWeight.w900,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: AppSpacing.lg),
            AppCard(
              color: context.palette.softBlue,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Standard pronunciation',
                    style: TextStyle(
                      color: context.palette.textSecondary,
                      fontSize: 11,
                      fontWeight: FontWeight.w800,
                    ),
                  ),
                  const SizedBox(height: AppSpacing.xs),
                  Text(
                    item.standardPronunciation,
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                  if (item.romanizedPronunciation.trim().isNotEmpty) ...[
                    const SizedBox(height: AppSpacing.xs),
                    RomanizedPronunciation(
                      key: const ValueKey('review-romanized-pronunciation'),
                      text: item.romanizedPronunciation,
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(height: AppSpacing.md),
            Text(item.summary, style: Theme.of(context).textTheme.bodyLarge),
            const SizedBox(height: AppSpacing.xxl),
            // 상세 시트도 결과 화면과 같은 eyebrow 체계를 쓴다. 같은 정보를
            // 다른 무게로 부르면 두 화면이 다른 제품처럼 읽힌다.
            const EyebrowLabel('Score details'),
            const SizedBox(height: AppSpacing.md),
            _HistoryScoreBreakdown(breakdown: item.scoreBreakdown),
            const SizedBox(height: AppSpacing.xxl),
            const SectionHeader(title: 'Pronunciation by word'),
            const SizedBox(height: AppSpacing.md),
            WordSyllableExplorer(words: item.words),
            const SizedBox(height: AppSpacing.xxl),
            // 기록을 본 다음에 할 수 있는 일은 하나뿐이다. 시트를 먼저 닫고
            // Practice 탭으로 넘긴다. 시트가 남으면 다음 화면을 가린다.
            PrimaryButton(
              key: const ValueKey('review-retry-practice'),
              label: 'Practice again',
              onPressed: () {
                Navigator.of(context).pop();
                onRetryPractice(item.toPracticeSentence());
              },
            ),
          ],
        ),
      ),
    );
  }
}

class _HistoryScoreBreakdown extends StatelessWidget {
  const _HistoryScoreBreakdown({required this.breakdown});

  final PracticeScoreBreakdown breakdown;

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Expanded(
          child: _HistoryScoreMetric(
            label: 'Accuracy',
            score: breakdown.accuracy,
          ),
        ),
        const SizedBox(width: AppSpacing.sm),
        Expanded(
          child: _HistoryScoreMetric(
            label: 'Fluency',
            score: breakdown.fluency,
          ),
        ),
        const SizedBox(width: AppSpacing.sm),
        Expanded(
          child: _HistoryScoreMetric(
            // 결과 화면 점수 카드와 같은 이름을 쓴다. 같은 completeness 점수를 화면마다 다르게 부르면 다른 지표로 오해한다.
            label: 'Full sentence',
            score: breakdown.completeness,
          ),
        ),
      ],
    );
  }
}

class _HistoryScoreMetric extends StatelessWidget {
  const _HistoryScoreMetric({required this.label, required this.score});

  final String label;
  final int score;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(
        horizontal: AppSpacing.xs,
        vertical: AppSpacing.md,
      ),
      decoration: BoxDecoration(
        color: context.palette.surface,
        borderRadius: BorderRadius.circular(AppSizes.radiusControl),
        border: Border.all(color: context.palette.border),
      ),
      child: Column(
        children: [
          Text(
            '$score',
            style: TextStyle(
              color: scoreColor(context, score),
              fontSize: 17,
              fontWeight: FontWeight.w900,
            ),
          ),
          const SizedBox(height: AppSpacing.xs),
          FittedBox(
            fit: BoxFit.scaleDown,
            child: Text(
              label,
              maxLines: 1,
              style: Theme.of(context).textTheme.bodyMedium,
            ),
          ),
        ],
      ),
    );
  }
}

String _dateLabel(DateTime value) {
  final local = value.toLocal();
  final month = local.month.toString().padLeft(2, '0');
  final day = local.day.toString().padLeft(2, '0');
  final hour = local.hour.toString().padLeft(2, '0');
  final minute = local.minute.toString().padLeft(2, '0');
  return '${local.year}-$month-$day $hour:$minute';
}
