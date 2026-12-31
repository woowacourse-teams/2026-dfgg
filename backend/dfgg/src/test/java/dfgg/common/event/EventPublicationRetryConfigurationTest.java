package dfgg.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.FailedEventPublications;

class EventPublicationRetryConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(FailedEventPublications.class, () -> mock(FailedEventPublications.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withUserConfiguration(PropertiesConfiguration.class, EventPublicationRetryScheduler.class);

    @Test
    void 수집_스케줄러를_켠_서버에서만_이벤트를_재시도한다() {
        // when & then
        contextRunner.withPropertyValues("collection.scheduler.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(EventPublicationRetryScheduler.class));
        contextRunner.withPropertyValues("collection.scheduler.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EventPublicationRetryScheduler.class));
    }

    // 야간 집계 컨테이너는 수집 서버의 환경 파일을 그대로 쓰고 수집 스케줄러만 인자로 끈다.
    @Test
    void 환경_변수로_수집을_켰어도_인자로_끄면_재시도하지_않는다() {
        // when & then
        contextRunner.withPropertyValues("COLLECTION_SCHEDULER_ENABLED=true", "collection.scheduler.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EventPublicationRetryScheduler.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventPublicationRetryProperties.class)
    static class PropertiesConfiguration {
    }
}
