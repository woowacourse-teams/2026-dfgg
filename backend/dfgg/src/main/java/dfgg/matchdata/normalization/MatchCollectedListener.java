package dfgg.matchdata.normalization;

import dfgg.matchdata.collection.MatchCollected;
import dfgg.matchdata.normalization.purchase.StoredParticipantItemPurchaseNormalizationService;
import dfgg.matchdata.normalization.rune.ParticipantRuneNormalizationService;
import dfgg.matchdata.normalization.rune.RuneNormalizationResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 수집한 경기의 참가자, 룬, 구매를 각각 정규화한다. 예외로 끝난 것만 따로 다시 시도한다.
 * <p>
 * 다시 실행해도 결과가 같아야 한다. 구매는 Data Dragon을 호출하므로 여기서 트랜잭션을 열지 않는다.
 * 리스너 ID는 저장된 이벤트가 가리키므로 바꾸지 않는다.
 */
@Component
public class MatchCollectedListener {

    // 재시도에서 또 실패해도 센다. Prometheus에서는 riot_collection_normalization_failures_total이 된다.
    private static final String FAILURES_METRIC = "riot.collection.normalization.failures";
    private static final String EXECUTOR = "applicationTaskExecutor";
    private static final Logger log = LoggerFactory.getLogger(MatchCollectedListener.class);

    private final MatchNormalizationService matchNormalizationService;
    private final ParticipantRuneNormalizationService runeNormalizationService;
    private final StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService;
    private final Counter participantFailures;
    private final Counter runeFailures;
    private final Counter purchaseFailures;

    public MatchCollectedListener(MatchNormalizationService matchNormalizationService,
                                  ParticipantRuneNormalizationService runeNormalizationService,
                                  StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService,
                                  MeterRegistry meterRegistry) {
        this.matchNormalizationService = matchNormalizationService;
        this.runeNormalizationService = runeNormalizationService;
        this.purchaseNormalizationService = purchaseNormalizationService;
        this.participantFailures = meterRegistry.counter(FAILURES_METRIC, "stage", "participant");
        this.runeFailures = meterRegistry.counter(FAILURES_METRIC, "stage", "rune");
        this.purchaseFailures = meterRegistry.counter(FAILURES_METRIC, "stage", "purchase");
    }

    @Async(EXECUTOR)
    @TransactionalEventListener(id = "matchdata.participant-normalization")
    public void normalizeParticipants(MatchCollected event) {
        countFailure(event, "참가자", participantFailures, () -> matchNormalizationService.save(
                matchNormalizationService.normalizeAsTierSample(event.matchId(), event.sampleTier())));
    }

    @Async(EXECUTOR)
    @TransactionalEventListener(id = "matchdata.rune-normalization")
    public void normalizeRunes(MatchCollected event) {
        countFailure(event, "룬", runeFailures, () -> {
            RuneNormalizationResult result = runeNormalizationService.normalize(event.matchId());
            // 원본 값 때문에 빠진 참가자는 다시 시도해도 같으므로 세기만 한다.
            if (result.hasFailures()) {
                log.warn("룬 정규화 일부 실패: matchId={}, savedRunes={}, failures={}",
                        event.matchId(), result.savedRunes(), result.failures());
                runeFailures.increment();
            }
        });
    }

    @Async(EXECUTOR)
    @TransactionalEventListener(id = "matchdata.purchase-normalization")
    public void normalizePurchases(MatchCollected event) {
        countFailure(event, "구매", purchaseFailures,
                () -> purchaseNormalizationService.normalizeMatch(event.matchId()));
    }

    /** 실패를 세고 예외를 그대로 던져 이벤트가 실패로 남게 한다. stack trace는 비동기 실행기가 남긴다. */
    private void countFailure(MatchCollected event, String target, Counter failures, Runnable normalization) {
        try {
            normalization.run();
        } catch (RuntimeException exception) {
            log.warn("{} 정규화 실패: matchId={}, reason={}", target, event.matchId(), exception.getMessage());
            failures.increment();
            throw exception;
        }
    }
}
