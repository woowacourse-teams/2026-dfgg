/**
 * 예외 처리와 로깅. 어떤 도메인에도 의존하지 않는다.
 * <p>
 * 모든 모듈이 하위 패키지의 타입을 직접 쓰므로 열어 둔다.
 */
@ApplicationModule(type = ApplicationModule.Type.OPEN, allowedDependencies = {})
package dfgg.common;

import org.springframework.modulith.ApplicationModule;
