package dfgg.stats.aggregation.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import dfgg.stats.item.AggregationStage;
import dfgg.stats.item.ItemStatsAggregationQueries;
import dfgg.stats.item.ItemStatsAggregationService;
import dfgg.stats.item.ItemStatsTable;
import dfgg.stats.position.ChampionPositionAggregationService;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "recommendation.recent-patch-window-size=1",
        "recommendation.aggregation.pair-buckets=3",
        "recommendation.aggregation.swap.lock-timeout=200ms",
        "recommendation.aggregation.swap.attempts=2",
        "recommendation.aggregation.swap.retry-delay=10ms"
})
@Sql("/sql/item-stats-aggregation-test-data.sql")
class StatsAggregationJobTest {

    private static final String EXPECTED = "stats_aggregation_job_expected";
    private static final List<String> COMPARED_TABLES = List.of(
            "champion_item_stats", "champion_item_rollup", "champion_pair_item_stats", "item_meta_stats",
            "champion_build_prefix_stats", "champion_build_next_item_stats", "champion_position_stats");

    @Autowired private JobOperator jobOperator;
    @Autowired private JobRepository jobRepository;
    @Autowired private Job statsAggregationJob;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;
    @Autowired private ItemStatsAggregationService itemStatsAggregationService;
    @Autowired private ChampionPositionAggregationService championPositionAggregationService;
    @Autowired private AggregationStage stage;
    @MockitoSpyBean private ItemStatsAggregationQueries queries;

    @BeforeEach
    void setUp() {
        clearBatchMetadata();
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS aggregation_stage CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS aggregation_old CASCADE");
        jdbcTemplate.execute("DELETE FROM champion_position_stats");
        // 기존 경로(트랜잭션 하나로 public에 집계)의 결과를 기대값으로 떠 둔다.
        itemStatsAggregationService.aggregate(1);
        championPositionAggregationService.aggregate();
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + EXPECTED + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + EXPECTED);
        for (String table : COMPARED_TABLES) {
            jdbcTemplate.execute("CREATE TABLE " + EXPECTED + "." + table + " AS SELECT * FROM public." + table);
        }
        clearServingStats();
    }

    @AfterEach
    void tearDown() {
        reset(queries);
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + EXPECTED + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS aggregation_stage CASCADE");
        clearBatchMetadata();
        // @SpringBootTest는 롤백하지 않는다. 경기가 남으면 다음 컨텍스트가 그 패치를 서빙 패치로 읽는다.
        clearServingStats();
        jdbcTemplate.execute("DELETE FROM recent_patches");
        jdbcTemplate.execute("DELETE FROM normalized_match_participants");
    }

    @Test
    @DisplayName("Job이 끝나면 통계가 기존 단일 트랜잭션 집계와 같고 임시 스키마는 남지 않는다")
    void run_WhenCompleted_ProduceSameStatsAsSingleTransactionAggregation() throws Exception {
        // given
        List<String> indexesBefore = publicIndexNames();

        // when
        JobExecution execution = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(stage.exists()).isFalse();
        assertThat(publicIndexNames()).isEqualTo(indexesBefore);
        assertSameAsExpected();
        assertThat(stepNames(execution)).contains(
                "prepare", "createStage", "championItemStats", "championItemRollup",
                "pairStats", "pairStatsBucket:bucket-0", "pairStatsBucket:bucket-1", "pairStatsBucket:bucket-2",
                "itemMetaStats", "championBuildPrefixStats", "championBuildNextItemStats",
                "buildIndexes", "vacuumAnalyze", "swap", "championPositions");
    }

    @Test
    @DisplayName("pair 구간 하나가 실패하면 서빙 통계는 그대로이고, 재시작하면 실패한 구간만 다시 돈다")
    void restart_WhenPairBucketFailed_RerunOnlyFailedBucket() throws Exception {
        // given
        doThrow(new IllegalStateException("주입한 실패"))
                .when(queries).aggregateChampionPairItemStats(eq(AggregationStage.STAGE), any(), eq(3), eq(1));
        JobExecution failed = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));
        long servingRowsAfterFailure = servingStatsRows();
        doCallRealMethod().when(queries).aggregateChampionPairItemStats(any(), any(), anyInt(), anyInt());

        // when
        JobExecution restarted = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(servingRowsAfterFailure).as("실패한 집계가 서빙 통계를 바꾸면 안 된다").isZero();
        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.getJobInstance().getInstanceId()).isEqualTo(failed.getJobInstance().getInstanceId());
        assertThat(stepNames(restarted))
                .doesNotContain("prepare", "createStage", "championItemStats", "championItemRollup",
                        "pairStatsBucket:bucket-0", "pairStatsBucket:bucket-2")
                .contains("pairStatsBucket:bucket-1", "itemMetaStats", "swap");
        assertSameAsExpected();
    }

    @Test
    @DisplayName("재시작 사이에 새 패치가 들어와도 첫 실행에서 정한 최근 패치로 집계한다")
    void restart_WhenNewPatchArrived_KeepRecentPatchesOfFirstRun() throws Exception {
        // given
        doThrow(new IllegalStateException("주입한 실패"))
                .when(queries).aggregateItemMetaStats(eq(AggregationStage.STAGE), any());
        jobOperator.start(statsAggregationJob, parameters("2026-11-28"));
        jdbcTemplate.update("""
                INSERT INTO normalized_match_participants (
                    match_id, patch, queue_id, puuid, participant_id, champion_id, team_id, position, win,
                    final_core_item_ids, core_item_purchase_order, core_item_purchase_order_complete)
                VALUES ('M9', '16.18', 420, 'm9-a', 1, 157, 100, 'MIDDLE', true, '6673', '6673', true)
                """);
        doCallRealMethod().when(queries).aggregateItemMetaStats(any(), any());

        // when
        JobExecution restarted = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(AggregationJobScope.recall(restarted.getExecutionContext()).recentPatches())
                .containsExactly("16.17");
    }

    @Test
    @DisplayName("정리 스크립트가 저장한 최근 패치로 집계한다. 경기가 적어 저장되지 않은 새 패치로 넘어가지 않는다")
    void run_WhenRecentPatchesSaved_AggregateWithSavedPatches() throws Exception {
        // given: 참가자의 최신 패치는 16.17이다
        jdbcTemplate.update("INSERT INTO recent_patches (patch) VALUES ('16.15')");

        // when
        JobExecution execution = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(AggregationJobScope.recall(execution.getExecutionContext()).recentPatches()).containsExactly("16.15");
        assertThat(jdbcTemplate.queryForList("SELECT DISTINCT patch FROM champion_position_stats", String.class))
                .containsExactly("16.15");
    }

    @Test
    @DisplayName("같은 날짜의 집계가 실행 중이면 새로 시작하지 않는다")
    void start_WhenSameRunDateIsRunning_Reject() {
        // given
        markRunning("2026-11-28");

        // when & then
        assertThatThrownBy(() -> jobOperator.start(statsAggregationJob, parameters("2026-11-28")))
                .isInstanceOf(JobExecutionAlreadyRunningException.class);
        assertThat(servingStatsRows()).isZero();
    }

    @Test
    @DisplayName("프로세스가 죽어 STARTED로 남은 실행을 복구하면 같은 날짜로 다시 시작해 끝까지 집계한다")
    void start_WhenStaleExecutionRecovered_CompleteSameRunDate() throws Exception {
        // given
        markRunning("2026-11-28");
        new StaleAggregationRecovery(jobRepository, jobOperator).run(null);

        // when
        JobExecution execution = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertSameAsExpected();
    }

    @Test
    @DisplayName("DB 연결이 끊겨 UNKNOWN으로 남은 실행은 그대로는 재시작되지 않고, 정리하면 실패한 단계부터 이어 간다")
    void start_WhenUnknownExecutionRecovered_ResumeFromFailedStep() throws Exception {
        // given
        doThrow(new IllegalStateException("주입한 실패"))
                .when(queries).aggregateChampionPairItemStats(eq(AggregationStage.STAGE), any(), eq(3), eq(1));
        JobExecution failed = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));
        doCallRealMethod().when(queries).aggregateChampionPairItemStats(any(), any(), anyInt(), anyInt());
        markUnknown(failed.getId());

        // when
        Throwable rejected = catchThrowable(
                () -> jobOperator.start(statsAggregationJob, parameters("2026-11-28")));
        new StaleAggregationRecovery(jobRepository, jobOperator).run(null);
        JobExecution resumed = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(rejected).isInstanceOf(JobRestartException.class);
        assertThat(resumed.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(stepNames(resumed))
                .doesNotContain("prepare", "createStage", "championItemStats", "pairStatsBucket:bucket-0")
                .contains("pairStatsBucket:bucket-1", "swap");
        assertSameAsExpected();
    }

    @Test
    @DisplayName("다른 날짜의 집계가 실행 중이면 prepare에서 멈추고 서빙 통계를 건드리지 않는다")
    void start_WhenAnotherRunDateIsRunning_FailAtPrepare() throws Exception {
        // given
        markRunning("2026-11-27");

        // when
        JobExecution execution = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(stepNames(execution)).containsExactly("prepare");
        assertThat(execution.getAllFailureExceptions())
                .anySatisfy(exception -> assertThat(exception).hasMessageContaining("다른 통계 집계가 실행 중"));
        assertThat(servingStatsRows()).isZero();
    }

    @Test
    @DisplayName("교체할 잠금을 못 잡으면 서빙 통계를 그대로 두고, 잠금이 풀린 뒤 재시작하면 교체만 다시 한다")
    void restart_WhenSwapLockTimedOut_RetrySwapOnly() throws Exception {
        // given
        JobExecution failed;
        try (Connection reader = dataSource.getConnection(); Statement statement = reader.createStatement()) {
            reader.setAutoCommit(false);
            statement.execute("LOCK TABLE public.champion_item_stats IN ACCESS SHARE MODE");
            failed = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));
            reader.rollback();
        }
        long servingRowsAfterFailure = servingStatsRows();

        // when
        JobExecution restarted = jobOperator.start(statsAggregationJob, parameters("2026-11-28"));

        // then
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(servingRowsAfterFailure).isZero();
        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(stepNames(restarted)).containsExactly("swap", "championPositions");
        assertSameAsExpected();
    }

    /** DB 연결이 끊겨 롤백하지 못했을 때처럼 실패한 실행과 실패한 단계를 UNKNOWN으로 바꾼다. */
    private void markUnknown(long jobExecutionId) {
        JobExecution execution = jobRepository.getJobExecution(jobExecutionId);
        for (StepExecution step : execution.getStepExecutions()) {
            if (step.getStatus() == BatchStatus.FAILED) {
                step.setStatus(BatchStatus.UNKNOWN);
                jobRepository.update(step);
            }
        }
        execution.setStatus(BatchStatus.UNKNOWN);
        jobRepository.update(execution);
    }

    private void markRunning(String runDate) {
        JobParameters parameters = parameters(runDate);
        JobInstance instance = jobRepository.createJobInstance(StatsAggregationJobConfiguration.JOB_NAME, parameters);
        JobExecution execution = jobRepository.createJobExecution(instance, parameters, new ExecutionContext());
        execution.setStatus(BatchStatus.STARTED);
        execution.setStartTime(java.time.LocalDateTime.now());
        jobRepository.update(execution);
    }

    private void assertSameAsExpected() {
        for (String table : COMPARED_TABLES) {
            String columns = String.join(", ", jdbcTemplate.queryForList("""
                    SELECT column_name FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = ? AND column_name <> 'id'
                    ORDER BY ordinal_position
                    """, String.class, table));
            assertThat(difference(table, columns, "public", EXPECTED)).as(table + " (public - 기대값)").isZero();
            assertThat(difference(table, columns, EXPECTED, "public")).as(table + " (기대값 - public)").isZero();
        }
    }

    private long difference(String table, String columns, String left, String right) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM (SELECT " + columns + " FROM " + left + "." + table
                + " EXCEPT ALL SELECT " + columns + " FROM " + right + "." + table + ") difference", Long.class);
    }

    private long servingStatsRows() {
        long total = 0;
        for (ItemStatsTable table : ItemStatsTable.values()) {
            total += jdbcTemplate.queryForObject("SELECT count(*) FROM public." + table.tableName(), Long.class);
        }
        return total;
    }

    private void clearServingStats() {
        for (ItemStatsTable table : ItemStatsTable.values()) {
            jdbcTemplate.execute("DELETE FROM public." + table.tableName());
        }
        jdbcTemplate.execute("DELETE FROM champion_position_stats");
    }

    private List<String> publicIndexNames() {
        return jdbcTemplate.queryForList("""
                SELECT indexname FROM pg_indexes
                WHERE schemaname = 'public'
                  AND tablename IN ('champion_item_stats', 'champion_item_rollup', 'champion_pair_item_stats', 'item_meta_stats',
                                    'champion_build_prefix_stats', 'champion_build_next_item_stats')
                ORDER BY indexname
                """, String.class);
    }

    private static List<String> stepNames(JobExecution execution) {
        return execution.getStepExecutions().stream().map(StepExecution::getStepName).toList();
    }

    private static JobParameters parameters(String runDate) {
        return new JobParametersBuilder()
                .addString(StatsAggregationJobConfiguration.RUN_DATE, runDate)
                .toJobParameters();
    }

    private void clearBatchMetadata() {
        for (String table : List.of("batch_step_execution_context", "batch_step_execution",
                "batch_job_execution_context", "batch_job_execution_params", "batch_job_execution",
                "batch_job_instance")) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
    }
}
