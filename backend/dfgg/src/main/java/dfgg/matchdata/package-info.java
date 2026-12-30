/**
 * Riot 원본 수집과 정규화한 경기 기록. 추천에 의존하지 않는다.
 * <p>
 * 통계는 수집 실행기만 부른다. 수집이 끝나면 바로 집계를 이어서 돌리기 때문이다.
 * 통계, 추천, 학습이 기록을 직접 읽으므로 하위 패키지까지 열어 둔다.
 */
@ApplicationModule(type = ApplicationModule.Type.OPEN)
package dfgg.matchdata;

import org.springframework.modulith.ApplicationModule;
