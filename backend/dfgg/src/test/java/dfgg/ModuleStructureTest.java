package dfgg;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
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

    @Test
    void 옮긴_도메인은_모듈로_본다() {
        // when
        ApplicationModules modules = ApplicationModules.of(DfggApplication.class);

        // then
        assertThat(modules.stream().map(module -> module.getBasePackage().getName()))
                .contains("dfgg.catalog", "dfgg.matchdata", "dfgg.stats", "dfgg.recommendation");
    }

    // Modulith는 아직 모듈이 아닌 패키지로 향하는 의존을 위반으로 보지 않아서 직접 확인한다.
    @Test
    void catalog는_다른_도메인에_의존하지_않는다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAPackage("dfgg.catalog..")
                .should().dependOnClassesThat(resideInAPackage("dfgg..")
                        .and(not(resideInAnyPackage("dfgg.catalog..", "dfgg.common.."))))
                .check(classes);
    }

    @Test
    void 경기_데이터는_통계와_추천에_의존하지_않는다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAPackage("dfgg.matchdata..")
                .should().dependOnClassesThat().resideInAnyPackage("dfgg.stats..", "dfgg.recommendation..")
                .check(classes);
    }

    @Test
    void 통계는_추천에_의존하지_않는다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAPackage("dfgg.stats..")
                .should().dependOnClassesThat().resideInAPackage("dfgg.recommendation..")
                .check(classes);
    }

    // 계층 패키지에 남은 코드로 되돌아가는 의존을 막는다.
    @Test
    void 통계와_추천은_옮긴_모듈에만_의존한다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAnyPackage("dfgg.stats..", "dfgg.recommendation..")
                .should().dependOnClassesThat(resideInAPackage("dfgg..")
                        .and(not(resideInAnyPackage("dfgg.stats..", "dfgg.recommendation..", "dfgg.matchdata..",
                                "dfgg.catalog..", "dfgg.common.."))))
                .check(classes);
    }

    // 실행기는 정규화를 직접 부른다. 이벤트로 바꾸면 이 예외를 없앤다.
    @Test
    void 원본_수집은_후속_처리에_의존하지_않는다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAPackage("dfgg.matchdata.collection..")
                .and().haveNameNotMatching(".*\\.RiotCollectionOrchestrator(\\$.*)?")
                .should().dependOnClassesThat(resideInAPackage("dfgg..")
                        .and(not(resideInAnyPackage("dfgg.matchdata.collection..", "dfgg.catalog..", "dfgg.common.."))))
                .check(classes);
    }

    @Test
    void 정규화는_후속_처리에_의존하지_않는다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideInAPackage("dfgg.matchdata.normalization..")
                .should().dependOnClassesThat(resideInAPackage("dfgg..")
                        .and(not(resideInAnyPackage("dfgg.matchdata..", "dfgg.catalog..", "dfgg.common.."))))
                .check(classes);
    }

    // 다른 모듈은 통계가 공개한 *Reader로만 읽는다.
    @Test
    void 통계_저장소는_통계만_쓴다() {
        // given
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dfgg");

        // when & then
        noClasses().that().resideOutsideOfPackages("dfgg.stats..")
                .should().dependOnClassesThat(resideInAPackage("dfgg.stats..").and(simpleNameEndingWith("Repository")))
                .check(classes);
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
