package dfgg.matchdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.common.event.EventPublicationRetryProperties;
import dfgg.common.event.EventPublicationRetryScheduler;
import dfgg.matchdata.collection.MatchCollected;
import dfgg.matchdata.collection.MatchCollectedPublisher;
import dfgg.matchdata.collection.RawMatch;
import dfgg.matchdata.collection.RawMatchRepository;
import dfgg.matchdata.collection.RawMatchTimeline;
import dfgg.matchdata.collection.RawMatchTimelineRepository;
import dfgg.matchdata.collection.RawMatchTimelineService;
import dfgg.matchdata.collection.riot.RiotClient;
import dfgg.matchdata.normalization.MatchNormalizationService;
import dfgg.matchdata.normalization.NormalizedMatch;
import dfgg.matchdata.normalization.purchase.StoredParticipantItemPurchaseNormalizationService;
import dfgg.matchdata.normalization.rune.ParticipantRuneNormalizationService;
import dfgg.matchdata.normalization.rune.RuneNormalizationResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.modulith.events.core.Staleness;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest
@ActiveProfiles("test")
class MatchCollectedEventTest {

    private static final String MATCH_ID = "KR_EVENT_1";
    private static final String TIER = "EMERALD";
    private static final String RUNE_LISTENER = "matchdata.rune-normalization";
    private static final long WAIT_MILLIS = 5_000;

    @MockitoBean
    private RiotClient riotClient;

    @MockitoBean
    private MatchNormalizationService matchNormalizationService;

    @MockitoBean
    private ParticipantRuneNormalizationService runeNormalizationService;

    @MockitoBean
    private StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService;

    @Autowired
    private RawMatchTimelineService timelineService;

    @Autowired
    private MatchCollectedPublisher matchCollectedPublisher;

    @Autowired
    private RawMatchRepository rawMatchRepository;

    @Autowired
    private RawMatchTimelineRepository timelineRepository;

    @Autowired
    private FailedEventPublications failedPublications;

    @Autowired
    private EventPublicationRegistry publicationRegistry;

    @Autowired
    private Staleness staleness;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    private NormalizedMatch normalized;

    @BeforeEach
    void setUp() {
        cleanUp();
        normalized = new NormalizedMatch(MATCH_ID, "16.24", 420, List.of());
        rawMatchRepository.save(new RawMatch(MATCH_ID, "{}"));
        when(riotClient.getRawMatchTimeline(MATCH_ID)).thenReturn("{}");
        when(matchNormalizationService.normalizeAsTierSample(MATCH_ID, TIER)).thenReturn(normalized);
        when(runeNormalizationService.normalize(anyString())).thenReturn(new RuneNormalizationResult(10, List.of()));
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM event_publication");
        timelineRepository.deleteAllInBatch();
        rawMatchRepository.deleteAllInBatch();
    }

    @Test
    void 경기를_수집하면_참가자와_룬과_구매를_각각_정규화하고_끝난_이벤트는_지운다() {
        // when
        boolean collected = timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        assertThat(collected).isTrue();
        verify(matchNormalizationService, timeout(WAIT_MILLIS)).save(normalized);
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        verify(purchaseNormalizationService, timeout(WAIT_MILLIS)).normalizeMatch(MATCH_ID);
        awaitPublications(0);
    }

    @Test
    void 룬_정규화가_실패해도_참가자와_구매는_완료되고_룬만_남는다() {
        // given
        double failuresBefore = failures("rune");
        when(runeNormalizationService.normalize(MATCH_ID)).thenThrow(new IllegalStateException("룬 저장 실패"));

        // when
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        verify(matchNormalizationService, timeout(WAIT_MILLIS)).save(normalized);
        verify(purchaseNormalizationService, timeout(WAIT_MILLIS)).normalizeMatch(MATCH_ID);
        awaitFailedRuneOnly();
        assertThat(failures("rune")).isEqualTo(failuresBefore + 1);
    }

    @Test
    void 참가자_정규화가_실패해도_룬과_구매는_완료된다() {
        // given
        double failuresBefore = failures("participant");
        when(matchNormalizationService.normalizeAsTierSample(MATCH_ID, TIER))
                .thenThrow(new IllegalStateException("Timeline 형식 오류"));

        // when
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        verify(purchaseNormalizationService, timeout(WAIT_MILLIS)).normalizeMatch(MATCH_ID);
        awaitPublications(1);
        await().untilAsserted(() -> assertThat(failures("participant")).isEqualTo(failuresBefore + 1));
    }

    @Test
    void 구매_정규화가_실패해도_참가자와_룬은_완료된다() {
        // given
        double failuresBefore = failures("purchase");
        when(purchaseNormalizationService.normalizeMatch(MATCH_ID))
                .thenThrow(new IllegalStateException("Data Dragon 응답 없음"));

        // when
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        verify(matchNormalizationService, timeout(WAIT_MILLIS)).normalizeAsTierSample(MATCH_ID, TIER);
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        awaitPublications(1);
        await().untilAsserted(() -> assertThat(failures("purchase")).isEqualTo(failuresBefore + 1));
    }

    @Test
    void 룬을_일부_참가자만_저장하면_실패로_세지만_다시_시도하지_않는다() {
        // given
        double failuresBefore = failures("rune");
        when(runeNormalizationService.normalize(MATCH_ID))
                .thenReturn(new RuneNormalizationResult(9, List.of("participantId=6: 보조 계열을 정할 수 없습니다.")));

        // when
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        await().untilAsserted(() -> assertThat(failures("rune")).isEqualTo(failuresBefore + 1));
        awaitPublications(0);
    }

    @Test
    void 구매_정규화는_전용_스레드에서_트랜잭션_없이_시작한다() {
        // given
        AtomicReference<String> thread = new AtomicReference<>();
        AtomicReference<Boolean> transactionActive = new AtomicReference<>();
        when(purchaseNormalizationService.normalizeMatch(MATCH_ID)).thenAnswer(invocation -> {
            transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            thread.set(Thread.currentThread().getName());
            return 1;
        });

        // when
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        await().untilAsserted(() -> assertThat(thread.get()).startsWith("event-"));
        assertThat(transactionActive.get()).isFalse();
        awaitPublications(0);
    }

    @Test
    void 이벤트를_기록하지_못하면_Timeline도_저장하지_않는다() {
        // given
        jdbcTemplate.execute("ALTER TABLE event_publication ADD CONSTRAINT reject_all CHECK (false) NOT VALID");

        // when & then
        try {
            assertThatThrownBy(() -> timelineService.collectRawMatchTimeline(MATCH_ID, TIER))
                    .hasMessageContaining("reject_all");
        } finally {
            jdbcTemplate.execute("ALTER TABLE event_publication DROP CONSTRAINT reject_all");
        }
        assertThat(timelineRepository.existsById(MATCH_ID)).isFalse();
    }

    @Test
    void 이미_저장된_경기는_이벤트를_다시_발행하지_않는다() {
        // given
        timelineService.collectRawMatchTimeline(MATCH_ID, TIER);
        verify(purchaseNormalizationService, timeout(WAIT_MILLIS)).normalizeMatch(MATCH_ID);
        awaitPublications(0);

        // when
        boolean collected = timelineService.collectRawMatchTimeline(MATCH_ID, TIER);

        // then
        assertThat(collected).isFalse();
        verify(purchaseNormalizationService, times(1)).normalizeMatch(MATCH_ID);
        awaitPublications(0);
    }

    @Test
    void 티어를_모르고_수집한_경기는_원본만_저장한다() {
        // when
        timelineService.collectRawMatchTimeline(MATCH_ID);

        // then
        assertThat(timelineRepository.existsById(MATCH_ID)).isTrue();
        awaitPublications(0);
        verify(runeNormalizationService, never()).normalize(any());
    }

    @Test
    void 처리_중에_앱이_종료된_이벤트는_재시도로_완료된다() {
        // given
        insertPublication(MATCH_ID, "PROCESSING", 1, Duration.ofMinutes(31));

        // when
        publicationRegistry.markStalePublicationsFailed(staleness);
        retryScheduler(50).retry();

        // then
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        awaitPublications(0);
    }

    @Test
    void 실행기에서_오래_기다린_이벤트는_멈춘_것으로_보지_않는다() {
        // given
        insertPublication(MATCH_ID, "PUBLISHED", 1, Duration.ofMinutes(29));
        insertPublication(MATCH_ID, "PROCESSING", 1, Duration.ofMinutes(29));

        // when
        publicationRegistry.markStalePublicationsFailed(staleness);

        // then
        assertThat(statuses()).containsExactlyInAnyOrder("PUBLISHED", "PROCESSING");
    }

    @Test
    void 한도까지_실패한_이벤트는_남겨_두고_뒤의_이벤트를_재시도한다() {
        // given
        insertPublication("KR_EXHAUSTED", "FAILED", 6, Duration.ofDays(2));
        insertPublication(MATCH_ID, "FAILED", 1, Duration.ofMinutes(6));

        // when
        retryScheduler(1).retry();

        // then
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        awaitPublications(1);
        verify(runeNormalizationService, never()).normalize("KR_EXHAUSTED");
    }

    @Test
    void 재시도_간격은_시도할_때마다_두_배가_된다() {
        // given
        insertPublication("KR_WAITING", "FAILED", 2, Duration.ofMinutes(9));
        insertPublication(MATCH_ID, "FAILED", 2, Duration.ofMinutes(11));

        // when
        retryScheduler(50).retry();

        // then
        verify(runeNormalizationService, timeout(WAIT_MILLIS)).normalize(MATCH_ID);
        awaitPublications(1);
        verify(runeNormalizationService, never()).normalize("KR_WAITING");
    }

    @Test
    void 오래된_이벤트도_방금_다시_보냈으면_기다린다() {
        // given
        insertPublication("KR_RUNNING", "PROCESSING", 2, Duration.ofMinutes(1));
        insertPublication("KR_FAILED", "FAILED", 2, Duration.ofMinutes(1));
        jdbcTemplate.update("UPDATE event_publication SET publication_date = now() - interval '2 days'");

        // when
        publicationRegistry.markStalePublicationsFailed(staleness);
        retryScheduler(50).retry();

        // then
        assertThat(statuses()).containsExactlyInAnyOrder("PROCESSING", "FAILED");
        assertThat(attempts()).containsExactly(2, 2);
    }

    @Test
    void 재시도가_또_실패하면_시도_횟수를_늘려_남긴다() {
        // given
        insertPublication(MATCH_ID, "FAILED", 5, Duration.ofDays(1));
        when(runeNormalizationService.normalize(MATCH_ID)).thenThrow(new IllegalStateException("룬 저장 실패"));
        EventPublicationRetryScheduler scheduler = retryScheduler(50);

        // when
        scheduler.retry();
        await().untilAsserted(() -> assertThat(attempts()).containsExactly(6));
        await().untilAsserted(() -> assertThat(statuses()).containsExactly("FAILED"));
        jdbcTemplate.update("UPDATE event_publication SET last_resubmission_date = now() - interval '30 days'");
        scheduler.retry();

        // then
        assertThat(attempts()).containsExactly(6);
        verify(runeNormalizationService, times(1)).normalize(MATCH_ID);
    }

    // 다시 발행하면 관리자가 고른 티어가 수집할 때의 티어를 덮어쓴다.
    @Test
    void 관리자_정규화는_끝나지_않은_이벤트가_있는_경기를_발행하지_않는다() {
        // given
        timelineRepository.save(new RawMatchTimeline(MATCH_ID, "{}"));
        insertPublication(MATCH_ID, "PUBLISHED", 1, Duration.ZERO);

        // when
        int published = matchCollectedPublisher.publishPendingMatches("PLATINUM");

        // then
        assertThat(published).isZero();
        assertThat(statuses()).containsExactly("PUBLISHED");
    }

    @Test
    void 관리자_정규화는_정규화하지_않은_경기가_한_묶음을_넘어도_모두_발행한다() {
        // given
        List<String> matchIds = IntStream.range(0, 101).mapToObj(index -> "KR_PENDING_" + index).toList();
        rawMatchRepository.saveAll(matchIds.stream().map(id -> new RawMatch(id, "{}")).toList());
        timelineRepository.saveAll(matchIds.stream().map(id -> new RawMatchTimeline(id, "{}")).toList());

        // when
        int published = matchCollectedPublisher.publishPendingMatches(TIER);

        // then
        assertThat(published).isEqualTo(101);
        awaitPublications(0);
        verify(purchaseNormalizationService, times(101)).normalizeMatch(anyString());
    }

    @Test
    void 관리자_정규화를_동시에_불러도_같은_경기를_한_번만_발행한다() {
        // given
        List<String> matchIds = IntStream.range(0, 101).mapToObj(index -> "KR_PENDING_" + index).toList();
        rawMatchRepository.saveAll(matchIds.stream().map(id -> new RawMatch(id, "{}")).toList());
        timelineRepository.saveAll(matchIds.stream().map(id -> new RawMatchTimeline(id, "{}")).toList());
        // 참가자 이벤트가 끝까지 남아야 나중에 부른 쪽이 대상에서 뺄 수 있다.
        when(matchNormalizationService.normalizeAsTierSample(anyString(), anyString()))
                .thenThrow(new IllegalStateException("정규화 실패"));

        // when
        CompletableFuture<Integer> first =
                CompletableFuture.supplyAsync(() -> matchCollectedPublisher.publishPendingMatches(TIER));
        CompletableFuture<Integer> second =
                CompletableFuture.supplyAsync(() -> matchCollectedPublisher.publishPendingMatches(TIER));

        // then
        assertThat(first.join() + second.join()).isEqualTo(101);
        awaitPublications(101);
    }

    @Test
    void 미완료_이벤트와_한도를_넘은_이벤트를_지표로_남긴다() {
        // given
        insertPublication("KR_EXHAUSTED", "FAILED", 6, Duration.ofHours(3));
        insertPublication("KR_WAITING", "FAILED", 1, Duration.ofMinutes(2));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        // when
        retryScheduler(50, registry).retry();

        // then
        assertThat(registry.get("event.publications").tag("state", "incomplete").gauge().value()).isEqualTo(2);
        assertThat(registry.get("event.publications").tag("state", "exhausted").gauge().value()).isEqualTo(1);
        assertThat(registry.get("event.publications.oldest.age").gauge().value())
                .isBetween(120.0, 180.0);
    }

    private EventPublicationRetryScheduler retryScheduler(int batchSize) {
        return retryScheduler(batchSize, new SimpleMeterRegistry());
    }

    private EventPublicationRetryScheduler retryScheduler(int batchSize, MeterRegistry registry) {
        return new EventPublicationRetryScheduler(jdbcTemplate, failedPublications,
                new EventPublicationRetryProperties(batchSize, 6, Duration.ofMinutes(5)), registry);
    }

    /** 앞서 발행돼 남아 있는 룬 정규화 이벤트를 만든다. */
    private void insertPublication(String matchId, String status, int attempts, Duration age) {
        jdbcTemplate.update("""
                INSERT INTO event_publication (id, listener_id, event_type, serialized_event, publication_date,
                                               status, completion_attempts, last_resubmission_date)
                VALUES (?, ?, ?, ?, now() - make_interval(secs => ?), ?, ?, now() - make_interval(secs => ?))
                """, UUID.randomUUID(), RUNE_LISTENER, MatchCollected.class.getName(),
                "{\"matchId\":\"" + matchId + "\",\"sampleTier\":\"" + TIER + "\"}",
                (double) age.toSeconds(), status, attempts, (double) age.toSeconds());
    }

    private void awaitPublications(int expected) {
        await().untilAsserted(() -> assertThat(statuses()).hasSize(expected));
    }

    private void awaitFailedRuneOnly() {
        await().untilAsserted(() -> assertThat(
                jdbcTemplate.queryForList("SELECT listener_id, status FROM event_publication"))
                .containsExactly(Map.of("listener_id", RUNE_LISTENER, "status", "FAILED")));
    }

    private List<String> statuses() {
        return jdbcTemplate.queryForList("SELECT status FROM event_publication", String.class);
    }

    private List<Integer> attempts() {
        return jdbcTemplate.queryForList("SELECT completion_attempts FROM event_publication", Integer.class);
    }

    private double failures(String stage) {
        return meterRegistry.get("riot.collection.normalization.failures").tag("stage", stage).counter().count();
    }
}
