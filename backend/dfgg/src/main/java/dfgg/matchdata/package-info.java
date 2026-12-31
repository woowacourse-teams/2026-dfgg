/**
 * Riot 원본 수집과 정규화한 경기 기록. 통계와 추천에 의존하지 않는다.
 * <p>
 * 통계, 추천, 학습이 기록을 직접 읽으므로 하위 패키지까지 열어 둔다.
 */
@ApplicationModule(
        type = ApplicationModule.Type.OPEN,
        allowedDependencies = {"catalog", "common"}
)
package dfgg.matchdata;

import org.springframework.modulith.ApplicationModule;
