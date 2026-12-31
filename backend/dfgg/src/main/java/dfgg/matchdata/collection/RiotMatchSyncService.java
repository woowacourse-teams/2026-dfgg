package dfgg.matchdata.collection;

import dfgg.matchdata.collection.riot.RiotClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수집할 플레이어의 매치 ID를 찾고 Raw Match와 Raw Timeline 수집 순서를 조율한다.
 * 표본 티어를 아는 경로에서는 원본을 모두 저장한 경기마다 {@link MatchCollected}가 발행된다.
 */
@Service
public class RiotMatchSyncService {

    private final RiotClient riotClient;
    private final RawMatchService rawMatchService;
    private final RawMatchTimelineService rawMatchTimelineService;

    public RiotMatchSyncService(
            RiotClient riotClient,
            RawMatchService rawMatchService,
            RawMatchTimelineService rawMatchTimelineService
    ) {
        this.riotClient = riotClient;
        this.rawMatchService = rawMatchService;
        this.rawMatchTimelineService = rawMatchTimelineService;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void syncMatches(
            List<String> puuids,
            int matchStart,
            int matchCount
    ) {
        List<String> distinctPuuids = new ArrayList<>(new LinkedHashSet<>(puuids));
        if (distinctPuuids.isEmpty()) {
            return;
        }

        RuntimeException firstFailure = null;
        LinkedHashSet<String> matchIds = new LinkedHashSet<>();
        for (String puuid : distinctPuuids) {
            try {
                matchIds.addAll(findMatchIds(puuid, matchStart, matchCount));
            } catch (RuntimeException exception) {
                if (firstFailure == null) {
                    firstFailure = exception;
                }
            }
        }

        if (!matchIds.isEmpty()) {
            Set<String> existingMatchIds = rawMatchService.findExistingMatchIds(matchIds);
            Set<String> existingTimelineIds = rawMatchTimelineService.findExistingMatchIds(matchIds);
            for (String matchId : matchIds) {
                try {
                    collectMatchIfAbsent(matchId, existingMatchIds.contains(matchId));
                    if (!existingTimelineIds.contains(matchId)) {
                        rawMatchTimelineService.collectRawMatchTimeline(matchId);
                    }
                } catch (RuntimeException exception) {
                    if (firstFailure == null) {
                        firstFailure = exception;
                    }
                }
            }
        }

        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    /**
     * 한 플레이어의 매치 ID를 조회한다.
     */
    public List<String> findMatchIds(String puuid, int matchStart, int matchCount) {
        return List.copyOf(riotClient.getMatchIds(puuid, matchStart, matchCount));
    }

    /** startTime 이후에 시작한 경기의 ID만 조회한다. */
    public List<String> findMatchIdsSince(String puuid, int matchCount, Instant startTime) {
        return List.copyOf(riotClient.getMatchIds(puuid, 0, matchCount, startTime));
    }

    /**
     * 한 매치의 Raw Match와 Timeline을 순서대로 수집한다.
     * 이미 저장된 원본은 건너뛰고, 하나라도 새로 준비했으면 true를 반환한다.
     * Timeline을 새로 저장하면 sampleTier를 담아 경기 수집이 끝났음을 알린다. 수집에 실패하면 예외를 그대로 전달한다.
     */
    public boolean syncMatch(String matchId, String sampleTier) {
        boolean matchAlreadyPersisted = rawMatchService.findExistingMatchIds(Set.of(matchId))
                .contains(matchId);
        boolean timelineAlreadyPersisted = rawMatchTimelineService.findExistingMatchIds(Set.of(matchId))
                .contains(matchId);

        collectMatchIfAbsent(matchId, matchAlreadyPersisted);
        if (!timelineAlreadyPersisted) {
            rawMatchTimelineService.collectRawMatchTimeline(matchId, sampleTier);
        }
        return !matchAlreadyPersisted || !timelineAlreadyPersisted;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void syncMissingTimelines() {
        rawMatchTimelineService.collectMissingTimelines();
    }

    // Timeline보다 Match 원본을 먼저 저장한다. Match 수집이 실패하면 이 매치의 Timeline은 수집하지 않는다.
    private void collectMatchIfAbsent(String matchId, boolean matchAlreadyPersisted) {
        if (!matchAlreadyPersisted) {
            rawMatchService.collectRawMatch(matchId);
        }
    }
}
