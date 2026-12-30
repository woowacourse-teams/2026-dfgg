package dfgg.recommendation.serving.dto;

import dfgg.recommendation.candidate.generator.transition.CachingBuildTransitionReader;

/**
 * @param servingVersion 응답에 쓰는 세대의 복제 버전
 * @param knownVersion   이 서버가 알고 있는 최신 복제 버전
 */
public record BuildCacheStatusResponse(long servingVersion, long knownVersion, long generation, boolean refreshing) {

    public static BuildCacheStatusResponse of(CachingBuildTransitionReader reader, long knownVersion) {
        return new BuildCacheStatusResponse(
                reader.servingStatsVersion(), knownVersion, reader.currentGeneration(), reader.isRefreshing());
    }
}
