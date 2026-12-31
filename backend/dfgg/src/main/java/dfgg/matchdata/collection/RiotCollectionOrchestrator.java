package dfgg.matchdata.collection;

import dfgg.matchdata.collection.player.RiotPlayerSyncService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Riot 데이터 자동 수집의 전체 순서만 조율한다. 플레이어를 조회하고 매치 원본을 저장하는 데까지 맡는다.
 * 정규화는 {@link MatchCollected}를 받는 쪽이 한다.
 */
@Service
public class RiotCollectionOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(RiotCollectionOrchestrator.class);
    private static final String QUEUE_TYPE = "RANKED_SOLO_5x5";
    private static final String MASTER_TIER = "MASTER";
    private static final String GRANDMASTER_TIER = "GRANDMASTER";
    private static final String CHALLENGER_TIER = "CHALLENGER";
    private static final Set<String> APEX_TIERS = Set.of(MASTER_TIER, GRANDMASTER_TIER, CHALLENGER_TIER);
    private static final Set<String> SUPPORTED_TIERS = Set.of(
            "IRON", "BRONZE", "SILVER", "GOLD", "PLATINUM", "EMERALD", "DIAMOND",
            MASTER_TIER, GRANDMASTER_TIER, CHALLENGER_TIER
    );
    private static final List<String> DIVISION_ORDER = List.of("IV", "III", "II", "I");

    private final RiotSchedulerProperties properties;
    private final RiotPlayerSyncService playerSyncService;
    private final RiotMatchSyncService matchSyncService;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    // 수집 위치는 메모리에만 둔다. 재시작하면 처음 페이지로 돌아가며, 배포 직후 duplicate가 튀면 DB로 옮긴다.
    private final Map<String, Integer> nextLeaguePages;
    private final Map<String, Integer> nextDivisionIndexes;
    private final Map<String, Boolean> leagueRangeHasPlayersByTier;
    private final Map<String, Integer> nextLeaguePlayerIndexes;
    // 페이지를 다 쓸 때까지 같은 페이지를 다시 조회하지 않도록 티어별로 마지막에 받은 페이지를 들고 있는다.
    private final Map<String, LeaguePage> currentLeaguePages;
    private final Map<String, Integer> nextApexPlayerIndexes;
    private int nextTierIndex;

    @Autowired
    public RiotCollectionOrchestrator(
            RiotSchedulerProperties properties,
            RiotPlayerSyncService playerSyncService,
            RiotMatchSyncService matchSyncService,
            MeterRegistry meterRegistry
    ) {
        this(properties, playerSyncService, matchSyncService, meterRegistry, Clock.systemUTC());
    }

    // 테스트가 현재 시각을 고정할 수 있도록 Clock을 받는 생성자를 따로 둔다.
    RiotCollectionOrchestrator(
            RiotSchedulerProperties properties,
            RiotPlayerSyncService playerSyncService,
            RiotMatchSyncService matchSyncService,
            MeterRegistry meterRegistry,
            Clock clock
    ) {
        this.properties = properties;
        this.playerSyncService = playerSyncService;
        this.matchSyncService = matchSyncService;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.nextLeaguePages = new HashMap<>();
        this.nextDivisionIndexes = new HashMap<>();
        this.leagueRangeHasPlayersByTier = new HashMap<>();
        this.nextLeaguePlayerIndexes = new HashMap<>();
        this.currentLeaguePages = new HashMap<>();
        this.nextApexPlayerIndexes = new HashMap<>();
        this.nextTierIndex = 0;
    }

    public void runOnce() {
        try {
            validateProperties();
        } catch (RuntimeException exception) {
            log.error("Riot 수집 스케줄러 설정이 올바르지 않습니다.", exception);
            return;
        }

        String sampleTier = properties.getTiers().get(nextTierIndex);
        log.info("Riot 데이터 수집 대상 티어: tier={}", sampleTier);

        // 이번 실행에서만 쓰는 집계다. 실행 사이에 숫자가 남지 않도록 필드가 아니라 지역 변수로 두고 넘겨준다.
        CollectionRunSummary summary = new CollectionRunSummary(sampleTier);
        try {
            List<String> collectedPuuids = collectPlayers(sampleTier);
            collectMatches(collectedPuuids, sampleTier, summary);

            if (properties.isRecoverMissingTimelines()) {
                collectMissingTimelines();
            }
        } finally {
            moveToNextTier();
            // 수집이 중간에 예외로 끝나도 그때까지 센 결과는 남긴다.
            report(summary);
        }
    }

    /** 이번 실행의 숫자는 요약 로그로, 앱이 뜬 뒤의 누적은 메트릭으로 남긴다. */
    private void report(CollectionRunSummary summary) {
        log.info("Riot 데이터 수집 실행 요약: {}", summary.describe());
        summary.publishTo(meterRegistry);
    }

    private List<String> collectPlayers(String tier) {
        if (APEX_TIERS.contains(tier)) {
            return collectApexPlayers(tier);
        }
        return collectLeaguePlayers(tier);
    }

    private List<String> collectApexPlayers(String tier) {
        RiotPlayerSyncService.SyncResult syncResult;
        try {
            syncResult = playerSyncService.syncApexLeague(QUEUE_TYPE, tier);
        } catch (RuntimeException ignored) {
            return List.of();
        }

        List<String> puuids = syncResult.puuids().stream()
                .distinct()
                .sorted()
                .toList();
        return selectNextApexPlayers(tier, puuids);
    }

    private List<String> selectNextApexPlayers(String tier, List<String> puuids) {
        if (puuids.isEmpty()) {
            nextApexPlayerIndexes.put(tier, 0);
            return List.of();
        }
        int nextPlayerIndex = nextApexPlayerIndexes.getOrDefault(tier, 0);
        int start = Math.floorMod(nextPlayerIndex, puuids.size());
        int count = Math.min(properties.getPlayerLimit(), puuids.size());
        List<String> selected = IntStream.range(0, count)
                .mapToObj(offset -> puuids.get((start + offset) % puuids.size()))
                .toList();
        nextApexPlayerIndexes.put(tier, (start + count) % puuids.size());
        return selected;
    }

    /**
     * 현재 리그 페이지의 플레이어를 순번대로 이어서 고르고, 페이지를 다 쓰면 다음 디비전·페이지로 넘어간다.
     * 페이지를 받지 못하면 위치를 그대로 두고 다음 실행에서 같은 페이지를 다시 시도한다.
     */
    private List<String> collectLeaguePlayers(String tier) {
        LeaguePage leaguePage = currentLeaguePage(tier);
        if (leaguePage == null) {
            return List.of();
        }
        if (leaguePage.isEmpty()) {
            moveToNextLeagueRange(tier);
            return List.of();
        }
        // 이번 디비전 바퀴에 플레이어가 있었다고 표시한다. 한 바퀴 내내 빈 페이지뿐이면 1페이지로 돌아간다.
        leagueRangeHasPlayersByTier.put(tier, true);

        int start = nextLeaguePlayerIndexes.getOrDefault(tier, 0);
        List<String> selected = leaguePage.playersFrom(start, properties.getPlayerLimit());
        int next = start + selected.size();
        // 페이지에 남은 플레이어가 있으면 다음 실행이 이어서 쓴다.
        if (next < leaguePage.size()) {
            nextLeaguePlayerIndexes.put(tier, next);
            return selected;
        }
        nextLeaguePlayerIndexes.put(tier, 0);
        moveToNextLeagueRange(tier);
        return selected;
    }

    /** 들고 있는 페이지가 현재 위치와 같으면 그대로 쓰고, 다르면 새로 받는다. 받지 못하면 null을 돌려준다. */
    private LeaguePage currentLeaguePage(String tier) {
        String division = currentDivision(tier);
        int page = nextLeaguePages.getOrDefault(tier, 1);
        LeaguePage cached = currentLeaguePages.get(tier);
        if (cached != null && cached.isAt(division, page)) {
            return cached;
        }
        try {
            RiotPlayerSyncService.SyncResult result = playerSyncService.syncLeagueEntries(QUEUE_TYPE, tier, division,
                    page);
            LeaguePage fetched = LeaguePage.of(division, page, result.puuids());
            currentLeaguePages.put(tier, fetched);
            return fetched;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void moveToNextLeagueRange(String tier) {
        // 들고 있던 페이지는 다 썼다. 다음 위치가 같은 페이지로 돌아와도(빈 리그에서 1페이지로 복귀) 새로 받게 버린다.
        currentLeaguePages.remove(tier);
        int nextDivisionIndex = nextDivisionIndexes.getOrDefault(tier, 0) + 1;
        if (nextDivisionIndex >= progressiveDivisions().size()) {
            nextDivisionIndex = 0;
            moveToNextLeaguePage(tier);
        }
        nextDivisionIndexes.put(tier, nextDivisionIndex);
    }

    private void moveToNextLeaguePage(String tier) {
        boolean hasPlayers = leagueRangeHasPlayersByTier.getOrDefault(tier, false);
        leagueRangeHasPlayersByTier.put(tier, false);

        if (!hasPlayers) {
            nextLeaguePages.put(tier, 1);
            return;
        }

        int nextLeaguePage = nextLeaguePages.getOrDefault(tier, 1);
        nextLeaguePages.put(tier, nextLeaguePage + 1);
    }

    private String currentDivision(String tier) {
        List<String> divisions = progressiveDivisions();
        int divisionIndex = nextDivisionIndexes.getOrDefault(tier, 0);
        return divisions.get(Math.min(divisionIndex, divisions.size() - 1));
    }

    private List<String> progressiveDivisions() {
        List<String> configured = properties.getDivisions();
        if (configured.size() != 1) {
            return configured;
        }
        int startIndex = DIVISION_ORDER.indexOf(configured.getFirst());
        if (startIndex < 0) {
            return configured;
        }
        return DIVISION_ORDER.subList(startIndex, DIVISION_ORDER.size());
    }

    private void moveToNextTier() {
        nextTierIndex = (nextTierIndex + 1) % properties.getTiers().size();
    }

    private void collectMatches(List<String> puuids, String sampleTier, CollectionRunSummary summary) {
        Set<String> attemptedMatchIds = new LinkedHashSet<>();
        List<String> limitedPuuids = puuids.stream()
                .limit(properties.getPlayerLimit())
                .toList();
        for (String puuid : limitedPuuids) {
            collectPlayerMatches(puuid, sampleTier, attemptedMatchIds, summary);
        }
    }

    /**
     * 한 플레이어의 매치 ID를 조회하고, 각 매치의 원본을 수집한다. 매치 ID 조회가 실패해도 다른 플레이어의 수집은 계속한다.
     */
    private void collectPlayerMatches(String puuid, String sampleTier, Set<String> attemptedMatchIds,
                                      CollectionRunSummary summary) {
        List<String> matchIds;
        try {
            // 최근 matchLookback 안에 시작한 경기만 받는다. 오래 쉰 플레이어는 빈 목록이라 매치 ID 조회 1회로 끝난다.
            Instant startTime = clock.instant().minus(properties.getMatchLookback());
            matchIds = matchSyncService.findMatchIdsSince(puuid, properties.getMatchCount(), startTime);
        } catch (RuntimeException exception) {
            log.warn("플레이어 매치 ID 조회 실패, 해당 플레이어의 매치 수집 생략: puuid={}", puuid, exception);
            return;
        }

        for (String matchId : matchIds) {
            // 여러 플레이어가 같은 매치를 조회할 수 있으므로 한 스케줄 실행 안에서는 한 번만 처리한다.
            // 이렇게 건너뛴 매치는 처리하지 않았으므로 요약에도 세지 않는다.
            if (attemptedMatchIds.add(matchId)) {
                processMatch(matchId, sampleTier, summary);
            }
        }
    }

    /** 한 매치의 원본을 수집하고 결과를 summary에 한 번 기록한다. 수집에 실패한 매치는 다음 실행에서 다시 시도한다. */
    private void processMatch(String matchId, String sampleTier, CollectionRunSummary summary) {
        try {
            summary.record(outcomeOf(matchSyncService.syncMatch(matchId, sampleTier)));
        } catch (RuntimeException exception) {
            log.warn("매치 원본 수집 실패: matchId={}", matchId, exception);
            summary.record(MatchCollectionOutcome.COLLECTION_FAILED);
        }
    }

    private MatchCollectionOutcome outcomeOf(boolean collected) {
        if (collected) {
            return MatchCollectionOutcome.COLLECTED;
        }
        return MatchCollectionOutcome.DUPLICATE;
    }

    private void collectMissingTimelines() {
        try {
            matchSyncService.syncMissingTimelines();
        } catch (RuntimeException ignored) {
            // 누락 Timeline 보완이 실패해도 수집 실행 자체는 종료한다.
        }
    }

    private void validateProperties() {
        validateTiers();
        validateLeagueSettings();
        validateCollectionLimits();
    }

    private void validateCollectionLimits() {
        if (properties.getPlayerPageSize() < 1 || properties.getPlayerPageSize() > 100) {
            throw new IllegalArgumentException("플레이어 처리 페이지 크기는 1 이상 100 이하여야 합니다.");
        }
        if (properties.getPlayerLimit() < 1 || properties.getPlayerLimit() > 100) {
            throw new IllegalArgumentException("한 번에 수집할 플레이어 수는 1 이상 100 이하여야 합니다.");
        }
        if (properties.getMatchCount() < 1 || properties.getMatchCount() > 100) {
            throw new IllegalArgumentException("플레이어당 조회할 매치 수는 1 이상 100 이하여야 합니다.");
        }
        if (properties.getMatchLookback().isNegative() || properties.getMatchLookback().isZero()) {
            throw new IllegalArgumentException("매치 조회 기간은 0보다 길어야 합니다.");
        }
    }

    private void validateLeagueSettings() {
        boolean onlyApexTiers = properties.getTiers().stream()
                .allMatch(APEX_TIERS::contains);
        if (onlyApexTiers) {
            return;
        }
        List<String> divisions = properties.getDivisions();

        if (divisions.isEmpty()) {
            throw new IllegalArgumentException("수집 대상 디비전은 하나 이상 설정해야 합니다.");
        }
        if (!DIVISION_ORDER.containsAll(divisions)) {
            throw new IllegalArgumentException("수집 대상 디비전은 IV, III, II, I 중에서 설정해야 합니다.");
        }

    }

    private void validateTiers() {
        List<String> tiers = properties.getTiers();

        if (tiers.isEmpty()) {
            throw new IllegalArgumentException("수집 대상 티어는 하나 이상 설정해야 합니다.");
        }
        if (!SUPPORTED_TIERS.containsAll(tiers)) {
            throw new IllegalArgumentException("수집 대상에 지원하지 않는 티어가 포함되어 있습니다.");
        }
    }

    /** 받아 온 리그 페이지 하나. 실행마다 같은 순번이 같은 플레이어를 가리키도록 puuid 순으로 정렬해 둔다. */
    private record LeaguePage(String division, int page, List<String> puuids) {

        private static LeaguePage of(String division, int page, List<String> puuids) {
            return new LeaguePage(division, page, puuids.stream().distinct().sorted().toList());
        }

        private boolean isAt(String division, int page) {
            return this.division.equals(division) && this.page == page;
        }

        private boolean isEmpty() {
            return puuids.isEmpty();
        }

        private int size() {
            return puuids.size();
        }

        private List<String> playersFrom(int start, int count) {
            return puuids.subList(start, Math.min(start + count, puuids.size()));
        }
    }
}
