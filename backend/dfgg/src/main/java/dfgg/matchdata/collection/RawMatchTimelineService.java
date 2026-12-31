package dfgg.matchdata.collection;

import dfgg.matchdata.collection.riot.RiotClient;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RawMatchTimelineService {

    private static final int TIMELINE_BATCH_SIZE = 100;

    private final RiotClient riotClient;
    private final RawMatchRepository rawMatchRepository;
    private final RawMatchTimelineRepository rawMatchTimelineRepository;
    private final MatchCollectedPublisher matchCollectedPublisher;

    public RawMatchTimelineService(
            RiotClient riotClient,
            RawMatchRepository rawMatchRepository,
            RawMatchTimelineRepository rawMatchTimelineRepository,
            MatchCollectedPublisher matchCollectedPublisher
    ) {
        this.riotClient = riotClient;
        this.rawMatchRepository = rawMatchRepository;
        this.rawMatchTimelineRepository = rawMatchTimelineRepository;
        this.matchCollectedPublisher = matchCollectedPublisher;
    }

    public Set<String> findExistingMatchIds(Collection<String> matchIds) {
        return rawMatchTimelineRepository.findExistingMatchIds(matchIds);
    }

    /** Timeline을 저장하고 경기 수집이 끝났음을 알린다. 이미 저장된 경기면 알리지 않고 false를 돌려준다. */
    public boolean collectRawMatchTimeline(String matchId, String sampleTier) {
        // Riot 호출이 DB 트랜잭션을 잡지 않도록 먼저 끝낸다.
        String rawData = riotClient.getRawMatchTimeline(matchId);
        return matchCollectedPublisher.saveTimeline(new RawMatchTimeline(matchId, rawData), sampleTier);
    }

    /** 표본 티어를 모르는 경로에서 원본만 저장한다. 정규화는 관리자 API로 티어를 정해 시작한다. */
    public boolean collectRawMatchTimeline(String matchId) {
        String rawData = riotClient.getRawMatchTimeline(matchId);
        RawMatchTimeline timeline = new RawMatchTimeline(matchId, rawData);

        return rawMatchTimelineRepository.insertIfAbsent(
                timeline.getMatchId(),
                timeline.getRawData()
        ) == 1;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void collectMissingTimelines() {
        RuntimeException firstFailure = null;
        String cursor = "";

        while (true) {
            List<String> matchIds = rawMatchRepository.findMatchIdsMissingTimelineAfter(
                    cursor,
                    PageRequest.of(0, TIMELINE_BATCH_SIZE)
            );
            if (matchIds.isEmpty()) {
                break;
            }
            for (String matchId : matchIds) {
                try {
                    collectRawMatchTimeline(matchId);
                } catch (RuntimeException exception) {
                    if (firstFailure == null) {
                        firstFailure = exception;
                    }
                }
            }
            cursor = matchIds.getLast();
        }

        if (firstFailure != null) {
            throw firstFailure;
        }
    }
}
