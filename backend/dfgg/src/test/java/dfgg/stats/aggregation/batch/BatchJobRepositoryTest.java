package dfgg.stats.aggregation.batch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class BatchJobRepositoryTest {

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Job 실행 기록을 DB 메타 테이블에 남긴다")
    void createJobInstance_WhenCreated_PersistToMetadataTable() {
        // given
        JobParameters parameters = new JobParametersBuilder()
                .addString("runDate", "2026-11-28")
                .toJobParameters();

        // when
        JobInstance instance = jobRepository.createJobInstance("batchJobRepositoryTest", parameters);

        // then
        try {
            Integer stored = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM batch_job_instance WHERE job_instance_id = ?",
                    Integer.class, instance.getInstanceId());
            assertThat(stored).as("resourceless 저장소면 재시작, 중복 실행 방지가 되지 않는다").isEqualTo(1);
        } finally {
            jobRepository.deleteJobInstance(instance);
        }
    }
}
