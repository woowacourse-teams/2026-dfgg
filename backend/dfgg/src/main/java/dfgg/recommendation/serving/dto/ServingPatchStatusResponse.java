package dfgg.recommendation.serving.dto;

/** @param recentPatches 응답에 쓰는 최근 패치. 높은 패치부터 쉼표로 잇는다 */
public record ServingPatchStatusResponse(String recentPatches) {
}
