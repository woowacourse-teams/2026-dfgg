package dfgg.recommendation.serving;

import java.util.Set;

/** 요청한 게임의 큐. 사용자 설정 게임과 훈련모드는 라인과 5대5 인원이 정해지지 않는다. */
public record GameQueue(Integer id) {

    /** 전적 API가 쓰는 값이다. 롤 클라이언트는 아래 CUSTOM_* 값을 보낸다. */
    private static final int CUSTOM_GAME = 0;
    private static final int CUSTOM_BLIND_PICK = 3100;
    private static final int CUSTOM_DRAFT_PICK = 3110;
    private static final int CUSTOM_TOURNAMENT_DRAFT = 3130;
    private static final int PRACTICE_TOOL = 3140;
    private static final Set<Integer> FREE_ROSTER_QUEUE_IDS = Set.of(CUSTOM_GAME, CUSTOM_BLIND_PICK, CUSTOM_DRAFT_PICK,
            CUSTOM_TOURNAMENT_DRAFT, PRACTICE_TOOL);

    /** 큐를 모르면 일반 게임으로 본다. */
    public boolean hasFreeRoster() {
        if (id == null) {
            return false;
        }
        return FREE_ROSTER_QUEUE_IDS.contains(id);
    }
}
