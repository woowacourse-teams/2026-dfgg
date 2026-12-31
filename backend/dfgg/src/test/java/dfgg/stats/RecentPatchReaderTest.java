package dfgg.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RecentPatchReaderTest {

    private final NormalizedMatchParticipantRepository participants = mock(NormalizedMatchParticipantRepository.class);

    @Autowired
    private JdbcClient jdbcClient;

    private RecentPatchReader reader;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM recent_patches").update();
        reader = new RecentPatchReader(jdbcClient, participants);
    }

    @Test
    @DisplayName("저장된 최근 패치가 있으면 그대로 쓰고 참가자 테이블을 훑지 않는다")
    void read_WhenSaved_UsesSavedPatchesOnly() {
        // given: 참가자에는 경기가 적어 저장되지 않은 16.11이 있을 수 있다
        jdbcClient.sql("INSERT INTO recent_patches (patch) VALUES ('16.9'), ('16.10')").update();

        // when & then
        assertThat(reader.read(2).patches()).containsExactlyInAnyOrder("16.10", "16.9");
        verifyNoInteractions(participants);
    }

    @Test
    @DisplayName("저장된 패치가 창보다 많으면 숫자로 가장 최신인 것부터 창 크기만큼 쓴다")
    void read_WhenSavedMoreThanWindow_KeepsNewest() {
        // given
        jdbcClient.sql("INSERT INTO recent_patches (patch) VALUES ('16.9'), ('16.10')").update();

        // when & then
        assertThat(reader.read(1).patches()).containsExactly("16.10");
    }

    @Test
    @DisplayName("저장된 패치가 없으면 참가자 테이블의 패치에서 고른다")
    void read_WhenNothingSaved_FallsBackToParticipants() {
        // given
        when(participants.findDistinctPatches()).thenReturn(List.of("16.8", "16.9", "16.10"));

        // when & then
        assertThat(reader.read(2).patches()).containsExactlyInAnyOrder("16.10", "16.9");
    }
}
