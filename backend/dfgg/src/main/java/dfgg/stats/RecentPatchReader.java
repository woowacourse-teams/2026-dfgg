package dfgg.stats;

import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 최근 패치를 읽는다. 야간 정리(prune-old-patches.sh)가 정해 저장한 목록을 집계와 추천이 함께 쓴다.
 * 저장된 목록이 없으면(첫 정리 전, 로컬) 참가자 테이블에 있는 패치에서 고른다.
 */
@Component
public class RecentPatchReader {

    private final JdbcClient jdbcClient;
    private final NormalizedMatchParticipantRepository participantRepository;

    public RecentPatchReader(JdbcClient jdbcClient, NormalizedMatchParticipantRepository participantRepository) {
        this.jdbcClient = jdbcClient;
        this.participantRepository = participantRepository;
    }

    public RecentPatchWindow read(int windowSize) {
        List<String> saved = jdbcClient.sql("SELECT patch FROM recent_patches").query(String.class).list();
        if (saved.isEmpty()) {
            return RecentPatchWindow.of(participantRepository.findDistinctPatches(), windowSize);
        }
        return RecentPatchWindow.of(saved, windowSize);
    }
}
