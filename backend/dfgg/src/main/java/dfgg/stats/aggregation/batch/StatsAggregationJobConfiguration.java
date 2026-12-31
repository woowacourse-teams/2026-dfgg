package dfgg.stats.aggregation.batch;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.item.AggregationScope;
import dfgg.stats.item.AggregationStage;
import dfgg.stats.item.ItemStatsAggregationQueries;
import dfgg.stats.item.ItemStatsAggregationService;
import dfgg.stats.item.ItemStatsTable;
import dfgg.stats.position.ChampionPositionAggregationService;
import java.time.Duration;
import java.util.List;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.DefaultJobParametersValidator;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 야간 통계 집계 Job(#326). 집계 SQL은 DB 안에서 돌고, Spring Batch는 단계별 커밋, 실패 단계부터 재시작,
 * 중복 실행 방지, 실행 기록을 맡는다. 통계 테이블은 임시 스키마에 적재한 뒤 한 트랜잭션에서 public과 바꿔 끼운다.
 */
@Configuration
public class StatsAggregationJobConfiguration {

    public static final String JOB_NAME = "statsAggregationJob";
    public static final String RUN_DATE = "runDate";

    private static final Logger log = LoggerFactory.getLogger(StatsAggregationJobConfiguration.class);

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final ItemStatsAggregationService itemStatsAggregationService;
    private final ChampionPositionAggregationService championPositionAggregationService;
    private final ItemStatsAggregationQueries queries;
    private final AggregationStage stage;
    private final RecentPatchReader recentPatches;
    private final int recentPatchWindowSize;
    private final int pairBuckets;
    private final SwapPolicy swapPolicy;

    public StatsAggregationJobConfiguration(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            ItemStatsAggregationService itemStatsAggregationService,
            ChampionPositionAggregationService championPositionAggregationService,
            ItemStatsAggregationQueries queries,
            AggregationStage stage,
            RecentPatchReader recentPatches,
            @Value("${recommendation.recent-patch-window-size}") int recentPatchWindowSize,
            @Value("${recommendation.aggregation.pair-buckets:4}") int pairBuckets,
            @Value("${recommendation.aggregation.swap.lock-timeout:5s}") String swapLockTimeout,
            @Value("${recommendation.aggregation.swap.attempts:3}") int swapAttempts,
            @Value("${recommendation.aggregation.swap.retry-delay:5s}") Duration swapRetryDelay
    ) {
        this.jobRepository = jobRepository;
        this.transactionManager = transactionManager;
        this.itemStatsAggregationService = itemStatsAggregationService;
        this.championPositionAggregationService = championPositionAggregationService;
        this.queries = queries;
        this.stage = stage;
        this.recentPatches = recentPatches;
        this.recentPatchWindowSize = recentPatchWindowSize;
        this.pairBuckets = pairBuckets;
        this.swapPolicy = new SwapPolicy(swapLockTimeout, swapAttempts, swapRetryDelay);
    }

    @Bean
    public Job statsAggregationJob() {
        return new JobBuilder(JOB_NAME, jobRepository)
                .validator(new DefaultJobParametersValidator(new String[]{RUN_DATE}, new String[]{}))
                .listener(new StepSummaryListener())
                .start(step("prepare", prepare()))
                .next(step("createStage", (contribution, context) -> finish(stage::create)))
                .next(statsStep("championItemStats", ItemStatsTable.CHAMPION_ITEM_STATS,
                        scope -> queries.aggregateChampionItemStats(AggregationStage.STAGE, scope)))
                .next(statsStep("championItemRollup", ItemStatsTable.CHAMPION_ITEM_ROLLUP,
                        scope -> queries.aggregateChampionItemRollup(AggregationStage.STAGE, scope)))
                .next(pairStats())
                .next(statsStep("itemMetaStats", ItemStatsTable.ITEM_META_STATS,
                        scope -> queries.aggregateItemMetaStats(AggregationStage.STAGE, scope)))
                .next(statsStep("championBuildPrefixStats", ItemStatsTable.CHAMPION_BUILD_PREFIX_STATS,
                        scope -> queries.aggregateChampionBuildPrefixStats(AggregationStage.STAGE, scope)))
                .next(statsStep("championBuildNextItemStats", ItemStatsTable.CHAMPION_BUILD_NEXT_ITEM_STATS,
                        scope -> queries.aggregateChampionBuildNextItemStats(AggregationStage.STAGE, scope)))
                .next(step("buildIndexes", (contribution, context) -> finish(stage::buildIndexes)))
                .next(autocommitStep("vacuumAnalyze", (contribution, context) -> finish(stage::vacuumAnalyze)))
                .next(autocommitStep("swap", swap()))
                .next(step("championPositions", (contribution, context) -> {
                    log.info("라인 분포 집계 완료: {}", championPositionAggregationService.aggregate());
                    return RepeatStatus.FINISHED;
                }))
                .build();
    }

    /** 다른 집계가 돌고 있으면 멈추고, 처음 실행이면 집계 범위를 정해 둔다. 재시작이면 정해 둔 범위를 그대로 쓴다. */
    private Tasklet prepare() {
        return (contribution, context) -> {
            JobExecution current = jobExecution(context);
            List<Long> others = jobRepository.findRunningJobExecutions(JOB_NAME).stream()
                    .map(JobExecution::getId)
                    .filter(id -> !id.equals(current.getId()))
                    .toList();
            if (!others.isEmpty()) {
                throw new IllegalStateException("다른 통계 집계가 실행 중입니다: jobExecutionId=" + others);
            }
            ExecutionContext jobContext = current.getExecutionContext();
            if (!AggregationJobScope.isRemembered(jobContext)) {
                AggregationJobScope.remember(jobContext,
                        itemStatsAggregationService.servingScope(recentPatches.read(recentPatchWindowSize)));
            }
            log.info("집계 범위: {}", AggregationJobScope.recall(jobContext));
            return RepeatStatus.FINISHED;
        };
    }

    /** 앞선 시도가 넣은 행을 비우고 다시 넣는다. 그래서 단계를 다시 실행해도 결과가 같다. */
    private Step statsStep(String name, ItemStatsTable table, ToIntFunction<AggregationScope> aggregate) {
        return step(name, (contribution, context) -> {
            stage.truncate(table);
            int rows = aggregate.applyAsInt(AggregationJobScope.recall(jobExecution(context).getExecutionContext()));
            contribution.incrementWriteCount(rows);
            return RepeatStatus.FINISHED;
        });
    }

    /** 구간마다 따로 커밋한다. 구간을 동시에 돌리면 DB 메모리를 줄이려고 나눈 의미가 없어서 차례로 돈다. */
    private Step pairStats() {
        Step bucketStep = step("pairStatsBucket", (contribution, context) -> {
            ExecutionContext bucketContext = context.getStepContext().getStepExecution().getExecutionContext();
            int bucket = bucketContext.getInt(PairBucketPartitioner.BUCKET);
            int buckets = bucketContext.getInt(PairBucketPartitioner.BUCKETS);
            stage.deletePairBucket(buckets, bucket);
            AggregationScope scope = AggregationJobScope.recall(jobExecution(context).getExecutionContext());
            contribution.incrementWriteCount(
                    queries.aggregateChampionPairItemStats(AggregationStage.STAGE, scope, buckets, bucket));
            return RepeatStatus.FINISHED;
        });
        return new StepBuilder("pairStats", jobRepository)
                .partitioner("pairStatsBucket", new PairBucketPartitioner())
                .step(bucketStep)
                .gridSize(pairBuckets)
                .taskExecutor(new SyncTaskExecutor())
                .build();
    }

    /** 교체가 이미 끝났으면(임시 스키마가 없으면) 건너뛴다. 커밋 직후 프로세스가 죽은 뒤 재시작한 경우다. */
    private Tasklet swap() {
        return (contribution, context) -> {
            if (!stage.exists()) {
                log.warn("임시 스키마가 없어 교체를 건너뜁니다. 이전 시도에서 교체가 끝났습니다");
                return RepeatStatus.FINISHED;
            }
            List<String> problems = stage.indexProblems();
            if (!problems.isEmpty()) {
                throw new IllegalStateException("교체 전 인덱스 검사 실패: " + problems);
            }
            swapWithRetry();
            return RepeatStatus.FINISHED;
        };
    }

    private void swapWithRetry() throws InterruptedException {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        for (int attempt = 1; ; attempt++) {
            try {
                transaction.executeWithoutResult(status -> stage.swap(swapPolicy.lockTimeout()));
                log.info("통계 테이블 교체 완료: attempt={}", attempt);
                return;
            } catch (DataAccessException exception) {
                if (attempt >= swapPolicy.attempts()) {
                    throw exception;
                }
                log.warn("통계 테이블 교체 실패, 다시 시도합니다: attempt={}, reason={}", attempt, exception.getMessage());
                Thread.sleep(swapPolicy.retryDelay().toMillis());
            }
        }
    }

    private Step step(String name, Tasklet tasklet) {
        return new StepBuilder(name, jobRepository).tasklet(tasklet, transactionManager).build();
    }

    /** VACUUM은 트랜잭션 안에서 못 하고, 교체는 시도마다 자기 트랜잭션을 연다. 단계 트랜잭션을 두지 않는다. */
    private Step autocommitStep(String name, Tasklet tasklet) {
        return new StepBuilder(name, jobRepository).tasklet(tasklet, new ResourcelessTransactionManager()).build();
    }

    private static RepeatStatus finish(Runnable work) {
        work.run();
        return RepeatStatus.FINISHED;
    }

    private static JobExecution jobExecution(ChunkContext context) {
        return context.getStepContext().getStepExecution().getJobExecution();
    }

    private record SwapPolicy(String lockTimeout, int attempts, Duration retryDelay) {
    }

    /** 끝나면 단계별 상태와 시간을 한 줄씩 남긴다. 실패했을 때 어느 단계까지 끝났는지 로그만 보고 알 수 있다. */
    private static class StepSummaryListener implements JobExecutionListener {

        @Override
        public void afterJob(JobExecution jobExecution) {
            for (StepExecution step : jobExecution.getStepExecutions()) {
                log.info("집계 단계: step={}, status={}, writeCount={}, durationMillis={}",
                        step.getStepName(), step.getStatus(), step.getWriteCount(), durationMillis(step));
            }
            log.info("통계 집계 Job 종료: status={}, exitCode={}", jobExecution.getStatus(),
                    jobExecution.getExitStatus().getExitCode());
        }

        private static long durationMillis(StepExecution step) {
            if (step.getStartTime() == null || step.getEndTime() == null) {
                return -1;
            }
            return Duration.between(step.getStartTime(), step.getEndTime()).toMillis();
        }
    }
}
