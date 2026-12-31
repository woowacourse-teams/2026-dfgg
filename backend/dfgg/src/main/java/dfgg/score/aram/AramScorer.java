package dfgg.score.aram;

import static dfgg.score.ScoreFeature.CHAMPION_DAMAGE;
import static dfgg.score.ScoreFeature.DAMAGE_TAKEN_PER_LIFE;
import static dfgg.score.ScoreFeature.GOLD;
import static dfgg.score.ScoreFeature.TURRET_DAMAGE;

import dfgg.score.BaseScore;
import dfgg.score.DfScore;
import dfgg.score.GameDuration;
import dfgg.score.MatchScorer;
import dfgg.score.ScoreCurve;
import dfgg.score.ScoreFeature;
import dfgg.score.ScoringParticipant;
import dfgg.score.ScoringParticipants;
import java.util.List;
import java.util.Set;

/**
 * 칼바람(아수라장 포함) 채점기. 포지션 없이 10명 평균과 견주고, 항목 가중치는 모두 같다. 데스 페널티와 표준화는 없다.
 */
public class AramScorer implements MatchScorer {

    /** 무작위 총력전(450), 아수라장(2400). */
    private static final Set<Integer> QUEUE_IDS = Set.of(450, 2400);
    private static final int MINIMUM_DURATION_SECONDS = 480;
    private static final List<ScoreFeature> FEATURES = List.of(CHAMPION_DAMAGE, GOLD, DAMAGE_TAKEN_PER_LIFE, TURRET_DAMAGE);

    @Override
    public boolean supports(int queueId) {
        return QUEUE_IDS.contains(queueId);
    }

    @Override
    public boolean isLongEnough(GameDuration duration) {
        return duration.isAtLeast(MINIMUM_DURATION_SECONDS);
    }

    /** 칼바람은 포지션이 없어 공통 검증 외에 따질 것이 없다. */
    @Override
    public void validate(ScoringParticipants participants) {
    }

    @Override
    public List<DfScore> score(ScoringParticipants participants, GameDuration duration) {
        return participants.mapEach(participant -> new DfScore(BaseScore.of(
                individualPerformance(participant, participants),
                participants.teamContributionOf(participant).score())));
    }

    private double individualPerformance(ScoringParticipant participant, ScoringParticipants match) {
        return FEATURES.stream()
                .mapToDouble(feature -> ScoreCurve.compare(participant.statOf(feature), match.averageOf(feature)))
                .average()
                .orElseThrow();
    }
}
