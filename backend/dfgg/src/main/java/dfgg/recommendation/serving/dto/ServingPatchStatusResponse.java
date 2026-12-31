package dfgg.recommendation.serving.dto;

/** @param recentPatches 응답에 쓰는 최근 패치. 높은 패치부터 쉼표로 잇고, 아직 따라오지 않았으면 빈 문자열이다 */
public record ServingPatchStatusResponse(String recentPatches) {
}
