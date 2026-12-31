package dfgg.common.event;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;

/**
 * 실패한 이벤트를 다시 보내는 기준.
 *
 * @param batchSize   한 번에 다시 보내는 이벤트 수
 * @param maxAttempts 첫 실행을 포함한 시도 횟수
 * @param backoff     첫 재시도까지 기다리는 시간. 시도할 때마다 두 배가 된다
 */
@ConfigurationProperties("event-publication.retry")
public record EventPublicationRetryProperties(int batchSize, int maxAttempts, Duration backoff) {

    public EventPublicationRetryProperties {
        Assert.isTrue(batchSize > 0, "event-publication.retry.batch-size는 1 이상이어야 합니다.");
        Assert.isTrue(maxAttempts > 0, "event-publication.retry.max-attempts는 1 이상이어야 합니다.");
        Assert.isTrue(backoff != null && backoff.isPositive(), "event-publication.retry.backoff는 0보다 길어야 합니다.");
    }
}
