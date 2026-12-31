package dfgg.common.event;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 실패한 이벤트를 간격을 늘려 가며 다시 보내고, 남아 있는 이벤트를 지표로 남긴다.
 * <p>
 * 다시 보낼 이벤트는 직접 고른다. Modulith는 필터보다 건수 제한을 먼저 적용해서, 한도를 넘은 이벤트가 쌓이면 나머지를 보내지 못한다.
 * <p>
 * 한도를 넘은 이벤트는 원인을 고친 뒤 completion_attempts를 1로 되돌리면 다시 보내고, 처리되면 지워진다.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "event-publication.retry", name = "enabled", havingValue = "true")
public class EventPublicationRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(EventPublicationRetryScheduler.class);

    // completion_attempts는 첫 실행부터 1이고, last_resubmission_date는 발행할 때 발행 시각으로 채워진다.
    private static final String FIND_DUE_SQL = """
            SELECT id
            FROM event_publication
            WHERE status = 'FAILED'
              AND completion_attempts < ?
              AND last_resubmission_date <= now() - make_interval(secs => ? * power(2, completion_attempts - 1))
            ORDER BY last_resubmission_date
            LIMIT ?
            """;
    private static final String BACKLOG_SQL = """
            SELECT count(*) AS incomplete,
                   count(*) FILTER (WHERE status = 'FAILED' AND completion_attempts >= ?) AS exhausted,
                   coalesce(extract(epoch FROM now() - min(publication_date)
                       FILTER (WHERE status <> 'FAILED' OR completion_attempts < ?)), 0) AS oldest_age_seconds
            FROM event_publication
            """;

    private final JdbcTemplate jdbcTemplate;
    private final FailedEventPublications failedPublications;
    private final EventPublicationRetryProperties properties;
    private volatile Backlog backlog = new Backlog(0, 0, 0);

    public EventPublicationRetryScheduler(JdbcTemplate jdbcTemplate, FailedEventPublications failedPublications,
                                          EventPublicationRetryProperties properties, MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.failedPublications = failedPublications;
        this.properties = properties;
        Gauge.builder("event.publications", this, gaugeOf(Backlog::incomplete))
                .tag("state", "incomplete").register(meterRegistry);
        Gauge.builder("event.publications", this, gaugeOf(Backlog::exhausted))
                .tag("state", "exhausted").register(meterRegistry);
        Gauge.builder("event.publications.oldest.age", this, gaugeOf(Backlog::oldestAgeSeconds))
                .baseUnit("seconds").register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${event-publication.retry.fixed-delay}")
    public void retry() {
        backlog = readBacklog();
        Set<UUID> due = new HashSet<>(jdbcTemplate.queryForList(FIND_DUE_SQL, UUID.class,
                properties.maxAttempts(), (double) properties.backoff().toSeconds(), properties.batchSize()));
        if (due.isEmpty()) {
            return;
        }
        log.info("실패한 이벤트 재시도: count={}, incomplete={}, exhausted={}",
                due.size(), backlog.incomplete(), backlog.exhausted());
        failedPublications.resubmit(ResubmissionOptions.defaults()
                .withBatchSize(Integer.MAX_VALUE)
                .withFilter(publication -> due.contains(publication.getIdentifier())));
    }

    private Backlog readBacklog() {
        return jdbcTemplate.queryForObject(BACKLOG_SQL, (row, index) -> new Backlog(
                row.getLong("incomplete"), row.getLong("exhausted"), row.getDouble("oldest_age_seconds")),
                properties.maxAttempts(), properties.maxAttempts());
    }

    private static ToDoubleFunction<EventPublicationRetryScheduler> gaugeOf(ToDoubleFunction<Backlog> value) {
        return scheduler -> value.applyAsDouble(scheduler.backlog);
    }

    private record Backlog(long incomplete, long exhausted, double oldestAgeSeconds) {
    }
}
