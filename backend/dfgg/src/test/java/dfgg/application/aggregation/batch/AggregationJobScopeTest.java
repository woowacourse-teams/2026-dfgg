package dfgg.application.aggregation.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dfgg.domain.itemstats.AggregationScope;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.infrastructure.item.ExecutionContext;

class AggregationJobScopeTest {

    @Test
    @DisplayName("저장한 집계 범위를 그대로 되살린다. 아무것도 매칭하지 않는 빈 문자열도 남는다")
    void recall_WhenRemembered_RestoreSameScope() {
        // given
        ExecutionContext context = new ExecutionContext();
        AggregationScope scope = new AggregationScope(
                List.of("16.9", "16.10"), List.of(""), List.of("EMERALD", "DIAMOND"));

        // when
        AggregationJobScope.remember(context, scope);
        AggregationScope recalled = AggregationJobScope.recall(context);

        // then
        assertThat(recalled.recentPatches()).containsExactlyInAnyOrder("16.9", "16.10");
        assertThat(recalled.excludedPatches()).containsExactly("");
        assertThat(recalled.tiers()).containsExactlyInAnyOrder("EMERALD", "DIAMOND");
    }

    @Test
    @DisplayName("prepare가 범위를 정하기 전에 읽으면 예외가 발생한다")
    void recall_WhenNotRemembered_ThrowIllegalStateException() {
        // when & then
        assertThatThrownBy(() -> AggregationJobScope.recall(new ExecutionContext()))
                .isInstanceOf(IllegalStateException.class);
    }
}
