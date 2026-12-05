package dfgg.application.aggregation.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.infrastructure.item.ExecutionContext;

class PairBucketPartitionerTest {

    @Test
    @DisplayName("구간 수만큼 나누고 구간마다 자기 번호와 전체 구간 수를 담는다")
    void partition_WhenGridSizeGiven_CreateOnePartitionPerBucket() {
        // when
        Map<String, ExecutionContext> partitions = new PairBucketPartitioner().partition(3);

        // then
        assertThat(partitions).containsOnlyKeys("bucket-0", "bucket-1", "bucket-2");
        assertThat(partitions.get("bucket-2").getInt(PairBucketPartitioner.BUCKET)).isEqualTo(2);
        assertThat(partitions.get("bucket-2").getInt(PairBucketPartitioner.BUCKETS)).isEqualTo(3);
    }

    @Test
    @DisplayName("구간 수가 1보다 작으면 예외가 발생한다")
    void partition_WhenGridSizeIsZero_ThrowIllegalArgumentException() {
        // when & then
        assertThatThrownBy(() -> new PairBucketPartitioner().partition(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
