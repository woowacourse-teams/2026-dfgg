/**
 * 칼바람 증강. 외부 통계와 게임 데이터를 모아 챔피언별 추천과 제목 이미지를 만든다.
 */
@ApplicationModule(allowedDependencies = {"catalog", "common"})
package dfgg.aram;

import org.springframework.modulith.ApplicationModule;
