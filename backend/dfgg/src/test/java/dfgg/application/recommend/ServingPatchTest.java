package dfgg.application.recommend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.application.recommend.v3.generator.RecentPatchWindowCache;
import dfgg.domain.match.RecentPatchWindow;
import dfgg.infrastructure.config.LeagueOfLegendsVersionProperties;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ServingPatchTest {

    private final RecentPatchWindowCache window = mock(RecentPatchWindowCache.class);
    private final LeagueOfLegendsVersionProperties fallback = new LeagueOfLegendsVersionProperties("16.18");

    @Test
    @DisplayName("관측된 패치 중 숫자로 가장 최신 패치를 운영 패치로 쓴다")
    void current_WhenPatchesObserved_UseNewest() {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of("16.9", "16.23", "16.24")));

        // when
        String patch = new ServingPatch(window, fallback).current();

        // then
        assertThat(patch).isEqualTo("16.24");
    }

    @Test
    @DisplayName("관측된 패치가 없으면 설정의 riot.version을 쓴다")
    void current_WhenNoPatchObserved_UseConfiguredVersion() {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of()));

        // when
        String patch = new ServingPatch(window, fallback).current();

        // then
        assertThat(patch).isEqualTo("16.18");
    }

    @Test
    @DisplayName("한 번 정한 운영 패치는 재기동 전까지 바뀌지 않는다. 기동 때 받은 아이템 카탈로그와 어긋나지 않게 하기 위해서다")
    void current_WhenCalledAgain_KeepFirstValue() {
        // given
        when(window.current())
                .thenReturn(new RecentPatchWindow(Set.of("16.23")))
                .thenReturn(new RecentPatchWindow(Set.of("16.24")));
        ServingPatch servingPatch = new ServingPatch(window, fallback);

        // when
        String first = servingPatch.current();
        String second = servingPatch.current();

        // then
        assertThat(second).isEqualTo(first).isEqualTo("16.23");
        verify(window, times(1)).current();
    }
}
