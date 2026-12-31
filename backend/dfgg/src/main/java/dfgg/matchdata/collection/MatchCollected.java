package dfgg.matchdata.collection;

/**
 * 경기의 Match와 Timeline 원본이 모두 저장됐다. JSON으로 저장되므로 필드를 바꾸면 남아 있던 이벤트를 읽지 못한다.
 *
 * @param sampleTier 경기를 찾은 플레이어의 티어. 참가자 전원의 표본 티어로 쓴다
 */
public record MatchCollected(String matchId, String sampleTier) {
}
