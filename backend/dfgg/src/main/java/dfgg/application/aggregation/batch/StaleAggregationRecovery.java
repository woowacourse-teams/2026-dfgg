package dfgg.application.aggregation.batch;

import java.time.LocalDateTime;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.batch.autoconfigure.JobLauncherApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/**
 * 끝나지 못한 집계 실행을 재시작할 수 있는 상태로 되돌린다. 실행 중인 집계가 정말 없을 때만 켠다.
 * 집계 스크립트가 집계 컨테이너가 없음을 확인한 뒤 켠다(#326).
 *
 * <ul>
 *   <li>STARTED: 프로세스가 죽어 남은 실행. Batch 6 {@code JobOperator.recover}로 정리한다</li>
 *   <li>UNKNOWN: DB 연결이 끊겨 롤백 여부를 모르는 실행. Batch는 위험하다고 재시작을 막지만, 이 Job은
 *   연결이 끊기면 서버가 트랜잭션을 롤백하고 모든 단계가 시작할 때 자기 결과를 비우므로 다시 해도 안전하다.
 *   FAILED로 바꿔 이어 가게 한다</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "dfgg.batch", name = "recover-stale", havingValue = "true")
public class StaleAggregationRecovery implements ApplicationRunner, Ordered {

    private static final Logger log = LoggerFactory.getLogger(StaleAggregationRecovery.class);
    private static final int RECENT_INSTANCES = 10;

    private final JobRepository jobRepository;
    private final JobOperator jobOperator;

    public StaleAggregationRecovery(JobRepository jobRepository, JobOperator jobOperator) {
        this.jobRepository = jobRepository;
        this.jobOperator = jobOperator;
    }

    @Override
    public void run(ApplicationArguments args) {
        recoverStarted();
        markUnknownAsFailed();
    }

    private void recoverStarted() {
        Set<JobExecution> stale = jobRepository.findRunningJobExecutions(StatsAggregationJobConfiguration.JOB_NAME);
        for (JobExecution execution : stale) {
            JobExecution recovered = jobOperator.recover(execution);
            log.warn("멈춘 집계 실행을 복구했습니다: jobExecutionId={}, status={}", recovered.getId(), recovered.getStatus());
        }
    }

    private void markUnknownAsFailed() {
        for (JobInstance instance : jobRepository.getJobInstances(
                StatsAggregationJobConfiguration.JOB_NAME, 0, RECENT_INSTANCES)) {
            JobExecution last = jobRepository.getLastJobExecution(instance);
            if (last == null || last.getStatus() != BatchStatus.UNKNOWN) {
                continue;
            }
            markFailed(jobRepository.getJobExecution(last.getId()));
        }
    }

    private void markFailed(JobExecution execution) {
        String reason = "UNKNOWN을 재시작 가능하도록 FAILED로 정리 (DB 연결 끊김, 단계가 멱등)";
        for (StepExecution step : execution.getStepExecutions()) {
            if (step.getStatus() != BatchStatus.UNKNOWN) {
                continue;
            }
            step.setStatus(BatchStatus.FAILED);
            step.setExitStatus(ExitStatus.FAILED.addExitDescription(reason));
            endIfOpen(step);
            jobRepository.update(step);
        }
        execution.setStatus(BatchStatus.FAILED);
        execution.setExitStatus(ExitStatus.FAILED.addExitDescription(reason));
        if (execution.getEndTime() == null) {
            execution.setEndTime(LocalDateTime.now());
        }
        jobRepository.update(execution);
        log.warn("롤백 여부를 모르는 집계 실행을 FAILED로 정리했습니다: jobExecutionId={}", execution.getId());
    }

    private static void endIfOpen(StepExecution step) {
        if (step.getEndTime() == null) {
            step.setEndTime(LocalDateTime.now());
        }
    }

    /** Job보다 먼저 돌아야 같은 날짜 재시작이 막히지 않는다. */
    @Override
    public int getOrder() {
        return JobLauncherApplicationRunner.DEFAULT_ORDER - 1;
    }
}
