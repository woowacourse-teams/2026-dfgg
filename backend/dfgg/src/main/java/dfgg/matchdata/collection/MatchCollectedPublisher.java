package dfgg.matchdata.collection;

import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 경기 수집이 끝났음을 알린다. 이벤트는 발행한 트랜잭션이 커밋될 때 함께 저장되므로, 커밋한 뒤 앱이 종료돼도 남는다.
 */
@Component
public class MatchCollectedPublisher {

    private static final int PENDING_PAGE_SIZE = 100;

    private final RawMatchRepository rawMatchRepository;
    private final RawMatchTimelineRepository timelineRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    public MatchCollectedPublisher(RawMatchRepository rawMatchRepository,
                                   RawMatchTimelineRepository timelineRepository,
                                   ApplicationEventPublisher eventPublisher,
                                   TransactionTemplate transactionTemplate) {
        this.rawMatchRepository = rawMatchRepository;
        this.timelineRepository = timelineRepository;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
    }

    /** Timeline 저장과 발행을 한 트랜잭션으로 묶는다. 이미 저장된 Timeline이면 발행하지 않고 false를 돌려준다. */
    public boolean saveTimeline(RawMatchTimeline timeline, String sampleTier) {
        return transactionTemplate.execute(status -> {
            boolean saved = timelineRepository.insertIfAbsent(timeline.getMatchId(), timeline.getRawData()) == 1;
            if (saved) {
                eventPublisher.publishEvent(new MatchCollected(timeline.getMatchId(), sampleTier));
            }
            return saved;
        });
    }

    /** 원본은 모두 있지만 참가자를 정규화하지 않은 경기를 발행하고, 발행한 경기 수를 돌려준다. 이벤트가 남은 경기는 뺀다. */
    // 관리자 API를 동시에 불러도 같은 경기를 두 번 발행하지 않게 한 번에 하나씩 실행한다.
    public synchronized int publishPendingMatches(String sampleTier) {
        int published = 0;
        String cursor = "";
        while (true) {
            List<String> matchIds = rawMatchRepository.findMatchIdsReadyForNormalizationAfter(
                    cursor, MatchCollected.class.getName(), PageRequest.of(0, PENDING_PAGE_SIZE));
            if (matchIds.isEmpty()) {
                return published;
            }
            transactionTemplate.executeWithoutResult(status -> matchIds.forEach(
                    matchId -> eventPublisher.publishEvent(new MatchCollected(matchId, sampleTier))));
            published += matchIds.size();
            cursor = matchIds.getLast();
        }
    }
}
