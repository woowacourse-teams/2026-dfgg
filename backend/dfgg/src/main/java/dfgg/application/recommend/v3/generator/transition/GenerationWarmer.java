package dfgg.application.recommend.v3.generator.transition;

/** 새 세대를 서빙에 올리기 전에 채운다. 실패해도 예외를 던지지 않는다. */
@FunctionalInterface
public interface GenerationWarmer {

    void warm(BuildTransitionReader target);
}
