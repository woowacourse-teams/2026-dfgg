package dfgg;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModuleStructureTest {

    // 의존해도 되는 모듈은 각 모듈의 package-info.java에 적는다.
    @Test
    void 모듈은_허용한_모듈에만_의존한다() {
        // when & then
        ApplicationModules.of(DfggApplication.class).verify();
    }

    // Modulith는 모듈 밖의 클래스로 향하는 의존을 위반으로 보지 않는다.
    @Test
    void 모든_클래스는_모듈에_속한다() {
        // given
        ApplicationModules modules = ApplicationModules.of(DfggApplication.class);

        // when
        List<String> outside = productionClasses().stream()
                .filter(type -> !type.isAssignableTo(DfggApplication.class))
                .filter(type -> isOutsideModules(type, modules))
                .map(JavaClass::getName)
                .toList();

        // then
        assertThat(outside).isEmpty();
    }

    // 실행기는 정규화를 직접 부른다. 이벤트로 바꾸면 이 예외를 없앤다.
    @Test
    void 원본_수집은_후속_처리에_의존하지_않는다() {
        // when & then
        noClasses().that().resideInAPackage("dfgg.matchdata.collection..")
                .and().haveNameNotMatching(".*\\.RiotCollectionOrchestrator(\\$.*)?")
                .should().dependOnClassesThat(resideInAPackage("dfgg..")
                        .and(not(resideInAnyPackage("dfgg.matchdata.collection..", "dfgg.catalog..", "dfgg.common.."))))
                .check(productionClasses());
    }

    // 다른 모듈은 통계가 공개한 *Reader로만 읽는다.
    @Test
    void 통계_저장소는_통계만_쓴다() {
        // when & then
        noClasses().that().resideOutsideOfPackages("dfgg.stats..")
                .should().dependOnClassesThat(resideInAPackage("dfgg.stats..").and(simpleNameEndingWith("Repository")))
                .check(productionClasses());
    }

    // 루트 패키지의 클래스도 getModuleByType에서는 모듈에 속한 것으로 나온다.
    private boolean isOutsideModules(JavaClass type, ApplicationModules modules) {
        return type.getPackageName().equals("dfgg") || modules.getModuleByType(type.getName()).isEmpty();
    }

    private JavaClasses productionClasses() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");
    }
}
