/**
 * 경기 기록에서 만든 표본, 승률, 전이 집계. 추천에 의존하지 않는다.
 * <p>
 * 대량 집계라 {@code normalized_match_participants}를 SQL로 직접 읽는다.
 * 반대로 추천의 {@code AggregatedBuildTransitionReader}는 {@code champion_build_*} 테이블을 SQL로 직접 읽는다.
 * 둘 다 Modulith가 찾지 못하는 의존이다.
 */
@ApplicationModule(
        type = ApplicationModule.Type.OPEN,
        allowedDependencies = {"matchdata", "catalog", "common"}
)
package dfgg.stats;

import org.springframework.modulith.ApplicationModule;
