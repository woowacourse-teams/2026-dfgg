package dfgg.domain.itemstats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AggregationTargetTest {

    @Test
    @DisplayName("스키마와 테이블 이름을 이어 SQL에 쓸 이름을 만든다")
    void qualify_WhenTableGiven_JoinSchemaAndTable() {
        // given
        AggregationTarget target = new AggregationTarget("aggregation_stage");

        // when
        String qualified = target.qualify(ItemStatsTable.CHAMPION_PAIR_ITEM_STATS);

        // then
        assertThat(qualified).isEqualTo("aggregation_stage.champion_pair_item_stats");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Public", "stage; DROP TABLE items", "stage.x", "1stage", "stage-x"})
    @DisplayName("소문자 식별자가 아닌 스키마 이름은 거부한다")
    void create_WhenSchemaIsNotLowercaseIdentifier_ThrowIllegalArgumentException(String schema) {
        // when & then
        assertThatThrownBy(() -> new AggregationTarget(schema))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
