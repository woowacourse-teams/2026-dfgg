package dfgg;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModuleStructureTest {

    @Test
    void 계층_패키지는_모듈로_보지_않는다() {
        // when
        ApplicationModules modules = ApplicationModules.of(DfggApplication.class);

        // then
        assertThat(modules.stream().map(module -> module.getBasePackage().getName()))
                .doesNotContain("dfgg.application", "dfgg.domain", "dfgg.infrastructure", "dfgg.presentation");
    }

    // 도메인을 옮기는 동안에는 위반을 보여 주기만 한다. 다 옮기면 verify()로 막는다.
    @Test
    void 모듈_구조와_위반_목록을_출력한다() {
        // when
        ApplicationModules modules = ApplicationModules.of(DfggApplication.class);

        // then
        modules.forEach(System.out::println);
        System.out.println("모듈 경계 위반: " + modules.detectViolations().getMessages());
    }
}
