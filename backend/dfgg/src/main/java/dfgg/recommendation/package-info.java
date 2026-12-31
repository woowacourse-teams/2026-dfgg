/**
 * 아이템과 룬 추천. 서빙과 학습이 같은 feature 계산을 쓰도록 한 모듈에 둔다.
 * <p>
 * 통계는 {@code dfgg.stats}가 공개한 {@code *Reader}로 읽는다.
 */
@ApplicationModule(
        type = ApplicationModule.Type.OPEN,
        allowedDependencies = {"stats", "matchdata", "catalog", "common"}
)
package dfgg.recommendation;

import org.springframework.modulith.ApplicationModule;
