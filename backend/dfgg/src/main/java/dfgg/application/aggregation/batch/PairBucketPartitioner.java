package dfgg.application.aggregation.batch;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.batch.core.partition.Partitioner;
import org.springframework.batch.infrastructure.item.ExecutionContext;

/** pair 통계를 내 챔피언 구간({@code champion_id % buckets})별로 나눈다. 재시작하면 끝나지 않은 구간만 다시 돈다. */
class PairBucketPartitioner implements Partitioner {

    static final String BUCKET = "pair.bucket";
    static final String BUCKETS = "pair.buckets";

    @Override
    public Map<String, ExecutionContext> partition(int gridSize) {
        if (gridSize < 1) {
            throw new IllegalArgumentException("pair 집계 구간 수는 1 이상이어야 합니다: " + gridSize);
        }
        Map<String, ExecutionContext> partitions = new LinkedHashMap<>();
        for (int bucket = 0; bucket < gridSize; bucket++) {
            ExecutionContext context = new ExecutionContext();
            context.putInt(BUCKET, bucket);
            context.putInt(BUCKETS, gridSize);
            partitions.put("bucket-" + bucket, context);
        }
        return partitions;
    }
}
