package dfgg.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dfgg.application.itemstats.ItemStatsAggregationResult;
import dfgg.application.itemstats.ItemStatsAggregationService;
import dfgg.application.recommend.v3.CandidateGenerator;
import dfgg.application.recommend.v3.CandidateTopK;
import dfgg.application.recommend.v3.CandidateUnion;
import dfgg.application.recommend.v3.GeneratorResult;
import dfgg.application.recommend.v3.HardValidityFilter;
import dfgg.application.recommend.v3.feature.CandidateFeatures;
import dfgg.application.recommend.v3.feature.FeatureExtractionPipeline;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.item.Item;
import dfgg.catalog.item.ItemService;
import dfgg.catalog.patch.PatchVersion;
import dfgg.domain.itemstats.ChampionItemStats;
import dfgg.domain.itemstats.ChampionItemStatsRepository;
import dfgg.domain.match.TierScope;
import dfgg.matchdata.collection.RawMatchTimeline;
import dfgg.matchdata.collection.RawMatchTimelineRepository;
import dfgg.matchdata.normalization.NormalizedMatchParticipant;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.matchdata.normalization.purchase.CoreItemAcquisition;
import dfgg.matchdata.normalization.purchase.CoreItemPurchaseOrderCalculator;
import dfgg.matchdata.normalization.purchase.MatchStateTimelineReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

/**
 * LTR 학습 데이터를 JSONL로 내보낸다.
 * <p>
 * feature 계산은 서빙과 같은 {@link FeatureExtractionPipeline}을 통과한다 —
 * Python은 여기서 나온 벡터를 그대로 학습에 쓰고 자체 계산을 하지 않는다.
 * 두 벌의 구현이 생기면 학습과 서빙이 서서히 어긋나고, 그 어긋남은 오프라인 지표로 드러나지 않는다.
 * <p>
 * 실행:
 * {@code ./gradlew evaluationTest --tests '*TrainingSetExportTest' -Devaluation.queries=300000}
 */
@SpringBootTest
@ActiveProfiles("evaluation")
@Tag("evaluation")
class TrainingSetExportTest {

    /** 목표 query 수. 실제 학습은 {@code -Devaluation.queries=300000} 권장. */
    private static final int TARGET_QUERIES = Integer.getInteger("evaluation.queries", 30_000);
    private static final int PARTICIPANTS_PER_MATCH = 3;
    private static final int RECENT_PATCH_WINDOW = 3;
    private static final double PLAUSIBLE_ALTERNATIVE_THRESHOLD = 0.05;
    private static final long MINIMUM_EXPECTED_PARTICIPANTS = 100_000L;

    @Autowired
    private NormalizedMatchParticipantRepository participantRepository;
    @Autowired
    private ChampionItemStatsRepository championItemStatsRepository;
    @Autowired
    private ItemStatsAggregationService aggregationService;
    @Autowired
    private ItemService itemService;
    @Autowired
    private List<CandidateGenerator> generators;
    @Autowired
    private CandidateTopK candidateTopK;
    @Autowired
    private HardValidityFilter hardValidityFilter;
    @Autowired
    private FeatureExtractionPipeline featurePipeline;
    @Autowired
    private RawMatchTimelineRepository rawMatchTimelineRepository;
    @Autowired
    private CoreItemPurchaseOrderCalculator purchaseOrderCalculator;
    @Autowired
    private MatchStateTimelineReader matchStateTimelineReader;
    @Autowired
    private ObjectMapper objectMapper;

    /** 집계·서빙과 같은 범위를 본다. 학습 데이터만 다른 티어를 보면 train/serve가 어긋난다. */
    @Autowired
    private TierScope tierScope;

    @Value("${recommendation.counter.minimum-base-rate:0.0}")
    private double counterMinimumBaseRate;

    private SnapshotQueryBuilder snapshotQueryBuilder;
    private ParticipantSampler participantSampler;
    private PurchaseSituationReader situationReader;
    private SnapshotTimelineReader snapshotTimelineReader;

    @BeforeEach
    void prepareSampler() {
        snapshotQueryBuilder = new SnapshotQueryBuilder(itemService.findCoreItemIds());
        snapshotTimelineReader = new SnapshotTimelineReader(
                matchStateTimelineReader, purchaseOrderCalculator, objectMapper, itemService.findCoreItemIds());
        participantSampler = new ParticipantSampler(tierScope);
        situationReader = new PurchaseSituationReader(
                objectMapper, purchaseOrderCalculator, itemService.findCoreItemIds());
    }
    private final GameSplit gameSplit = new GameSplit(0.8);
    private final RelevanceLabeler labeler = new RelevanceLabeler(PLAUSIBLE_ALTERNATIVE_THRESHOLD);

    @Test
    @DisplayName("학습 데이터를 JSONL로 내보내고 라벨 분포·제외율·표본 대표성을 보고한다")
    void exportTrainingSet() throws IOException {
        assertThat(participantRepository.count())
                .as("실 매치 데이터가 있는 DB를 가리켜야 한다. 참가자 수")
                .isGreaterThan(MINIMUM_EXPECTED_PARTICIPANTS);

        String latestPatch = latestPatch();
        aggregateStatistics(latestPatch);
        Map<Long, Item> itemById = itemService.findItemsByIds(
                        itemService.findCoreItemIds().stream().map(Long::valueOf).toList()).stream()
                .collect(Collectors.toMap(Item::getItemId, Function.identity(), (first, second) -> first));

        Path outputPath = Path.of(System.getProperty("evaluation.export.path", "../ml/data/train.jsonl"));
        Files.createDirectories(outputPath.toAbsolutePath().getParent());
        // Python은 JSONL만으로는 각 feature 칸이 무엇인지 알 수 없다. 스키마를 함께 내보낸다.
        new FeatureSchemaExporter().export(outputPath.toAbsolutePath().getParent());
        // 학습 줄에는 아이템 번호만 있다. 평가가 "마법 저항 Core" 같은 아이템을 태그로 고를 수 있게 함께 내보낸다.
        new ItemCatalogExporter().export(outputPath.toAbsolutePath().getParent(), itemById.values());

        ExportStats stats = new ExportStats();
        long startedAt = System.currentTimeMillis();
        try (Writer out = Files.newBufferedWriter(outputPath);
             TrainingRowWriter writer = new TrainingRowWriter(out)) {
            exportQueries(writer, stats, itemById, latestPatch);
        }
        long durationMillis = System.currentTimeMillis() - startedAt;

        String report = stats.render(outputPath, durationMillis, latestPatch,
                tierScope.values(), counterMinimumBaseRate);
        System.out.println(report);
        new EvaluationReportWriter().write(Path.of("../tasks/eval-training-set.md"), report);

        assertThat(stats.exportedQueries).as("내보낸 query 수").isPositive();
        assertThat(stats.rowsWithGroundTruth)
                .as("query마다 정답(등급 3)이 정확히 하나여야 한다")
                .isEqualTo(stats.exportedQueries);
    }

    /**
     * 붙은 DB의 통계 테이블을 다시 집계한다. {@code -Devaluation.aggregate=false}면 DB에 있는 통계를 그대로 쓴다.
     * 재학습(U11)은 야간 집계가 막 끝난 main을 읽기 전용 계정으로 읽으므로 다시 집계하지 않는다.
     */
    private void aggregateStatistics(String latestPatch) {
        if (!aggregate()) {
            System.out.println("집계: 생략 (DB의 현재 통계를 쓴다. excludeTestPatch는 적용되지 않는다)");
            return;
        }
        // patch split의 test 패치를 통계에서 뺀다. 빼지 않으면 모델이 "아직 오지 않은 패치"를
        // 이미 본 셈이 되어 지표가 낙관적으로 나온다 (T11에서 patch split이 game split보다
        // 높게 나온 원인으로 의심한 지점이다). 서빙은 전체 패치로 집계하므로 여기서만 다르다.
        Set<String> excludedPatches = excludedPatches(latestPatch);
        ItemStatsAggregationResult aggregation =
                aggregationService.aggregate(RECENT_PATCH_WINDOW, excludedPatches);
        System.out.printf("집계: 제외 패치=%s, 최근 윈도=%s%n", excludedPatches, aggregation.recentPatches());
        if (excludedPatches.isEmpty()) {
            return;
        }
        // AssertJ의 doesNotContainAnyElementsOf는 빈 컬렉션을 받으면 예외를 던진다.
        assertThat(aggregation.recentPatches())
                .as("제외한 패치가 최근 윈도에 남아 있으면 누수가 그대로다")
                .doesNotContainAnyElementsOf(excludedPatches);
    }

    private Set<String> excludedPatches(String latestPatch) {
        if (excludeTestPatch()) {
            return Set.of(latestPatch);
        }
        return Set.of();
    }

    private boolean aggregate() {
        return Boolean.parseBoolean(System.getProperty("evaluation.aggregate", "true"));
    }

    /** 기본은 누수 차단. 비교용으로 옛 방식(전체 패치 집계)을 보려면 false로 끈다. */
    private boolean excludeTestPatch() {
        return Boolean.parseBoolean(System.getProperty("evaluation.excludeTestPatch", "true"));
    }

    private void exportQueries(
            TrainingRowWriter writer, ExportStats stats, Map<Long, Item> itemById, String latestPatch
    ) {
        int page = 0;
        while (stats.exportedQueries < TARGET_QUERIES) {
            // 해시 순서로 뽑는다. match_id 순은 곧 시간순이라 앞에서 자르면 오래된 패치만 남는다.
            List<String> matchIds = participantRepository.findSampledMatchIds(tierScope.values(), PageRequest.of(page++, 500));
            if (matchIds.isEmpty()) {
                break;
            }
            for (String matchId : matchIds) {
                if (stats.exportedQueries >= TARGET_QUERIES) {
                    return;
                }
                exportMatch(matchId, writer, stats, itemById, latestPatch);
            }
        }
    }

    private void exportMatch(
            String matchId, TrainingRowWriter writer, ExportStats stats,
            Map<Long, Item> itemById, String latestPatch
    ) {
        List<NormalizedMatchParticipant> matchParticipants = participantRepository.findByMatchId(matchId);
        // 타임라인 원본은 경기당 한 번만 읽는다. 승률 지표의 상황 값(구매 시각·골드)과
        // 게임 상황 feature(구매 직전의 10명 상태)가 같이 쓴다. 타임라인이 없는 DB면 둘 다 비어 나간다.
        long timelineStartedAt = System.nanoTime();
        String rawTimeline = rawMatchTimelineRepository.findById(matchId)
                .map(RawMatchTimeline::getRawData)
                .orElse(null);
        SnapshotTimelineReader.SnapshotTimelines timelines = snapshotTimelineReader.read(rawTimeline);
        stats.timelineNanos += System.nanoTime() - timelineStartedAt;
        int used = 0;
        for (NormalizedMatchParticipant participant
                : participantSampler.sample(matchParticipants, matchId, matchParticipants.size())) {
            if (used >= PARTICIPANTS_PER_MATCH) {
                return;
            }
            // 스냅샷마다 그 Core를 산 시각 직전의 게임 상황을 싣는다. 만들 수 없으면 상황만 "모름"이고 스냅샷은 그대로다.
            Optional<List<CoreItemAcquisition>> acquisitions = timelines.acquisitionsOf(participant);
            List<SnapshotQuery> snapshots = snapshotQueryBuilder.buildWithSituation(
                    matchParticipants, participant.getPuuid(), participant.getPatch(),
                    timelines.states(), acquisitions);
            if (snapshots.isEmpty()) {
                continue;
            }
            used++;
            stats.countGameSituation(timelines, acquisitions, snapshots);
            if (acquisitions.isPresent()) {
                stats.countHeldCoreMismatches(snapshots,
                        timelines.countHeldCoreMismatches(participant, acquisitions.get(), snapshots));
            }
            Map<Long, Double> baseRates = baseRatesOf(participant);
            List<PurchaseSituation> situations = situationReader.read(rawTimeline, participant, matchParticipants);
            for (SnapshotQuery snapshot : snapshots) {
                SnapshotOutcome outcome = new SnapshotOutcome(
                        participant.getWin(), situations.get(snapshot.purchaseStep()));
                exportSnapshot(snapshot, snapshots, writer, stats, itemById, baseRates, latestPatch, outcome);
            }
        }
    }

    private void exportSnapshot(
            SnapshotQuery snapshot, List<SnapshotQuery> allSnapshots, TrainingRowWriter writer,
            ExportStats stats, Map<Long, Item> itemById, Map<Long, Double> baseRates, String latestPatch,
            SnapshotOutcome outcome
    ) {
        stats.attemptedQueries++;

        List<GeneratorResult> results = new ArrayList<>();
        for (CandidateGenerator generator : generators) {
            results.add(generator.generate(snapshot.query(), candidateTopK.of(generator.source())));
        }
        CandidateUnion valid = hardValidityFilter.filter(
                CandidateUnion.merge(results), snapshot.query().purchasedItemIds(), itemById);

        boolean groundTruthSurvived = valid.candidates().stream()
                .anyMatch(candidate -> candidate.itemId() == snapshot.groundTruthItemId());
        if (!groundTruthSurvived) {
            // 정답이 후보에 없으면 이 query로는 랭킹을 학습할 수 없다. 버리고 비율을 남긴다.
            stats.droppedQueries++;
            return;
        }

        List<Long> laterPurchases = allSnapshots.stream()
                .filter(other -> other.purchaseStep() > snapshot.purchaseStep())
                .map(SnapshotQuery::groundTruthItemId)
                .toList();
        RelevanceLabeler.Context context = new RelevanceLabeler.Context(
                snapshot.groundTruthItemId(), laterPurchases, baseRates);

        String qid = snapshot.matchId() + "#" + snapshot.query().myChampionId() + "#" + snapshot.purchaseStep();
        String splitGame = splitOf(!gameSplit.isTrain(snapshot.matchId()));
        String splitPatch = splitOf(snapshot.query().patch().equals(latestPatch));

        for (CandidateFeatures features : featurePipeline.extract(valid, snapshot.query())) {
            int label = labeler.label(features.itemId(), context);
            stats.countLabel(label);
            writer.write(new TrainingRow(
                    qid, label, features.itemId(), features.vector(),
                    snapshot.matchId(), snapshot.query().patch(),
                    Math.toIntExact(snapshot.query().myChampionId()),
                    snapshot.query().position().name(), snapshot.purchaseStep(),
                    splitGame, splitPatch, outcome.win(), outcome.situation()));
        }
        stats.exportedQueries++;
        stats.countSituation(outcome.situation());
        if (!snapshot.query().situation().isUnknown()) {
            stats.exportedQueriesWithGameSituation++;
        }
        stats.rowsWithGroundTruth++;
        stats.countCoverage(snapshot.query().position(), snapshot.query().myChampionId(),
                snapshot.query().patch(), snapshot.query().tier());
    }

    private Map<Long, Double> baseRatesOf(NormalizedMatchParticipant participant) {
        ChampionPosition position = new dfgg.catalog.champion.ChampionPositionNormalizer()
                .normalize(participant.getPosition()).orElseThrow();
        List<ChampionItemStats> stats = championItemStatsRepository
                .findByChampionIdAndPosition(participant.getChampionId(), position);
        int gameCount = stats.stream().mapToInt(ChampionItemStats::getChampionGameCountAll).max().orElse(0);
        if (gameCount == 0) {
            return Map.of();
        }
        Map<Long, Double> baseRates = new HashMap<>();
        stats.forEach(stat -> baseRates.put(
                stat.getItemId(), (double) stat.getPurchaseCountAll() / gameCount));
        return baseRates;
    }

    private String latestPatch() {
        return participantRepository.findDistinctPatches().stream()
                .map(PatchVersion::of)
                .max(Comparator.naturalOrder())
                .orElseThrow()
                .value();
    }

    /** query 하나의 결과·상황 메타 값. feature 계산에는 들어가지 않는다. */
    private record SnapshotOutcome(boolean win, PurchaseSituation situation) {
    }

    /** 표본이 전체를 대표하는지, 무엇을 얼마나 버렸는지를 남긴다. */
    private static final class ExportStats {

        private int attemptedQueries;
        private int exportedQueries;
        private int droppedQueries;
        private int rowsWithGroundTruth;
        private int queriesWithPurchaseMinute;
        private int queriesWithTeamGoldDiff;
        private int queriesWithOwnTotalGold;
        private int exportedQueriesWithGameSituation;
        private long gameSituationSnapshots;
        private long heldCoreMismatchSnapshots;
        private long timelineNanos;
        private final Map<String, Long> gameSituationOutcomes = new LinkedHashMap<>();
        private final Map<Integer, Long> labelCounts = new LinkedHashMap<>();
        private final Map<ChampionPosition, Long> positionCounts = new LinkedHashMap<>();
        private final Map<Long, Long> championCounts = new HashMap<>();
        private final Map<String, Long> patchCounts = new HashMap<>();
        private final Map<String, Long> tierCounts = new HashMap<>();

        /** 스냅샷을 만든 참가자마다, 게임 상황을 만들었는지와 못 만들었다면 왜인지를 센다. */
        private void countGameSituation(
                SnapshotTimelineReader.SnapshotTimelines timelines,
                Optional<List<CoreItemAcquisition>> acquisitions, List<SnapshotQuery> snapshots
        ) {
            gameSituationOutcomes.merge(gameSituationOutcomeOf(timelines, acquisitions, snapshots), 1L, Long::sum);
        }

        private String gameSituationOutcomeOf(
                SnapshotTimelineReader.SnapshotTimelines timelines,
                Optional<List<CoreItemAcquisition>> acquisitions, List<SnapshotQuery> snapshots
        ) {
            if (!snapshots.getFirst().query().situation().isUnknown()) {
                return "상황을 만듦";
            }
            if (!timelines.found()) {
                return "모름: 타임라인 원본 없음";
            }
            if (timelines.states().isEmpty()) {
                return "모름: 상태 기록을 만들지 못함(시각이나 참가자 번호가 빠진 기록)";
            }
            if (acquisitions.isEmpty()) {
                return "모름: Core를 얻은 시각을 알 수 없음";
            }
            return "모름: 다시 계산한 구매 순서가 저장된 순서와 다름";
        }

        /** 게임 상황을 만든 스냅샷 중, 그 시각의 내 실제 Core 보유가 구매 이력과 다른 것을 센다(샀다가 판 Core). */
        private void countHeldCoreMismatches(List<SnapshotQuery> snapshots, long mismatches) {
            gameSituationSnapshots += snapshots.stream()
                    .filter(snapshot -> !snapshot.query().situation().isUnknown())
                    .count();
            heldCoreMismatchSnapshots += mismatches;
        }

        private void countSituation(PurchaseSituation situation) {
            queriesWithPurchaseMinute += presence(situation.purchaseMinute());
            queriesWithTeamGoldDiff += presence(situation.teamGoldDiff());
            queriesWithOwnTotalGold += presence(situation.ownTotalGold());
        }

        private int presence(Object value) {
            if (value == null) {
                return 0;
            }
            return 1;
        }

        private String filledShare(int filled) {
            return String.format("%d (%.1f%%)", filled, 100.0 * filled / Math.max(exportedQueries, 1));
        }

        private void countLabel(int label) {
            labelCounts.merge(label, 1L, Long::sum);
        }

        private void countCoverage(
                ChampionPosition position, long championId, String patch, String tier) {
            positionCounts.merge(position, 1L, Long::sum);
            championCounts.merge(championId, 1L, Long::sum);
            patchCounts.merge(patch, 1L, Long::sum);
            // 티어 필터가 실제로 걸렸는지 리포트에서 눈으로 확인할 수 있어야 한다.
            tierCounts.merge(tierLabel(tier), 1L, Long::sum);
        }

        private String render(Path outputPath, long durationMillis, String latestPatch,
                              List<String> tiers, double counterMinimumBaseRate) {
            long totalRows = labelCounts.values().stream().mapToLong(Long::longValue).sum();
            StringBuilder report = new StringBuilder();
            report.append("# LTR 학습 데이터 export 결과\n\n");
            report.append("| 항목 | 값 |\n|---|---|\n");
            report.append("| 출력 | `").append(outputPath).append("` |\n");
            // 산출물이 어떤 설정에서 나왔는지 남긴다. EC2 사이로 파일만 옮기면 이력이 사라진다.
            report.append("| 티어 범위 | ").append(tiers).append(" |\n");
            report.append(String.format("| counter base rate 하한 | %.4f |%n", counterMinimumBaseRate));
            report.append("| 시도한 query | ").append(attemptedQueries).append(" |\n");
            report.append("| 내보낸 query | ").append(exportedQueries).append(" |\n");
            report.append("| 제외된 query | ").append(droppedQueries).append(" (")
                    .append(String.format("%.1f%%", 100.0 * droppedQueries / Math.max(attemptedQueries, 1)))
                    .append(" — 정답이 후보에 없어 랭킹을 학습할 수 없는 경우) |\n");
            report.append("| 총 행 수 | ").append(totalRows).append(" |\n");
            report.append("| query당 평균 후보 | ")
                    .append(String.format("%.1f", (double) totalRows / Math.max(exportedQueries, 1))).append(" |\n");
            report.append("| 최신 패치(patch split의 test) | ").append(latestPatch).append(" |\n");
            report.append("| 소요 시간 | ").append(durationMillis / 1000).append("초 |\n");
            report.append("| 처리 속도 | ")
                    .append(String.format("%.1f query/s", 1000.0 * exportedQueries / Math.max(durationMillis, 1)))
                    .append(" |\n\n");

            report.append("## 게임 상황 feature (구매 직전의 10명 상태)\n\n| 항목 | 값 |\n|---|---|\n");
            report.append("| 내보낸 query 중 게임 상황이 있는 것 | ").append(exportedQueriesWithGameSituation).append(" (")
                    .append(String.format("%.1f%%", 100.0 * exportedQueriesWithGameSituation / Math.max(exportedQueries, 1)))
                    .append(") |\n");
            report.append("| 타임라인 읽기에 쓴 시간 | ").append(timelineNanos / 1_000_000_000L).append("초 |\n");
            // 내 Core는 구매 이력(끝까지 남은 Core)에서, 다른 선수의 Core는 그 시각의 실제 보유에서 읽는다.
            // 내가 샀다가 판 Core가 있으면 그 사이의 스냅샷에서 내 Core 가격이 적게 잡힌다. 그 크기다.
            report.append("| 게임 상황을 만든 스냅샷 중 내 실제 Core 보유가 구매 이력과 다른 것 | ")
                    .append(heldCoreMismatchSnapshots).append(" / ").append(gameSituationSnapshots).append(" (")
                    .append(String.format("%.1f%%", 100.0 * heldCoreMismatchSnapshots / Math.max(gameSituationSnapshots, 1)))
                    .append(") |\n\n");
            long gameSituationParticipants = gameSituationOutcomes.values().stream().mapToLong(Long::longValue).sum();
            report.append("스냅샷을 만든 참가자 ").append(gameSituationParticipants).append("명의 결과:\n\n");
            report.append("| 결과 | 참가자 | 비중 |\n|---|---|---|\n");
            gameSituationOutcomes.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .forEach(entry -> report.append("| ").append(entry.getKey()).append(" | ")
                            .append(entry.getValue()).append(" | ")
                            .append(String.format("%.1f%%", 100.0 * entry.getValue() / Math.max(gameSituationParticipants, 1)))
                            .append(" |\n"));
            report.append("\n");

            report.append("## 라벨 분포\n\n| 등급 | 의미 | 행 수 | 비중 |\n|---|---|---|---|\n");
            Map<Integer, String> meanings = Map.of(
                    3, "실제 다음 구매", 2, "같은 게임에서 이후 구매",
                    1, "그럴듯한 대안", 0, "나머지");
            for (int label = 3; label >= 0; label--) {
                long count = labelCounts.getOrDefault(label, 0L);
                report.append("| ").append(label).append(" | ").append(meanings.get(label))
                        .append(" | ").append(count).append(" | ")
                        .append(String.format("%.1f%%", 100.0 * count / Math.max(totalRows, 1))).append(" |\n");
            }

            report.append("\n## 승률 지표 상황 칸 채움 (query 기준)\n\n| 칸 | 채운 query |\n|---|---|\n");
            report.append("| purchase_minute | ").append(filledShare(queriesWithPurchaseMinute)).append(" |\n");
            report.append("| team_gold_diff | ").append(filledShare(queriesWithTeamGoldDiff)).append(" |\n");
            report.append("| own_total_gold | ").append(filledShare(queriesWithOwnTotalGold)).append(" |\n");

            report.append("\n## 표본 대표성\n\n| 포지션 | query | 비중 |\n|---|---|---|\n");
            for (ChampionPosition position : ChampionPosition.values()) {
                long count = positionCounts.getOrDefault(position, 0L);
                report.append("| ").append(position).append(" | ").append(count).append(" | ")
                        .append(String.format("%.1f%%", 100.0 * count / Math.max(exportedQueries, 1)))
                        .append(" |\n");
            }
            report.append("\n고유 챔피언 수: **").append(championCounts.size()).append("종**\n");

            report.append("\n### 티어 분포\n\n| 티어 | query |\n|---|---|\n");
            tierCounts.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .forEach(entry -> report.append(
                            String.format("| %s | %,d |%n", entry.getKey(), entry.getValue())));

            report.append("\n### 패치 분포 (상위 10)\n\n| 패치 | query |\n|---|---|\n");
            patchCounts.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(10)
                    .forEach(entry -> report.append("| ").append(entry.getKey())
                            .append(" | ").append(entry.getValue()).append(" |\n"));
            long latestPatchQueries = patchCounts.getOrDefault(latestPatch, 0L);
            report.append("\n최신 패치(").append(latestPatch).append(") query: **")
                    .append(latestPatchQueries).append("건** — patch split의 test 세트\n");
            return report.toString();
        }
    }

    private static String splitOf(boolean test) {
        if (test) {
            return "test";
        }
        return "train";
    }

    private static String tierLabel(String tier) {
        if (tier == null) {
            return "(없음)";
        }
        return tier;
    }
}
