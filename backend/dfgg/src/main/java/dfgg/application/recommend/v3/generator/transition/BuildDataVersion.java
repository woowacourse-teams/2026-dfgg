package dfgg.application.recommend.v3.generator.transition;

import java.util.Set;

/**
 * Build 전이 결과를 바꾸는 데이터 조건. 하나라도 바뀌면 캐시한 결과를 다시 읽어야 한다.
 *
 * @param statsVersion 복제가 서빙 테이블을 바꿔 끼울 때마다 오르는 값
 */
record BuildDataVersion(Set<String> recentPatches, Set<Long> coreItemIds, long statsVersion) {

    BuildDataVersion {
        recentPatches = Set.copyOf(recentPatches);
        coreItemIds = Set.copyOf(coreItemIds);
    }
}
