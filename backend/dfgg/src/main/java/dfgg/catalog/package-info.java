/**
 * 챔피언, 아이템, 룬, 스펠, 이미지, 패치 같은 게임 기본 정보. 다른 도메인에 의존하지 않는다.
 * <p>
 * 거의 모든 도메인이 이 타입들을 직접 쓰므로 하위 패키지까지 열어 둔다.
 */
@ApplicationModule(
        type = ApplicationModule.Type.OPEN,
        allowedDependencies = "common"
)
package dfgg.catalog;

import org.springframework.modulith.ApplicationModule;
