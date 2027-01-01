package dfgg.recommendation.rune;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchWindow;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RuneRecommendationPatchTest {

    private final RecentPatchWindowCache window = mock(RecentPatchWindowCache.class);

    @Test
    @DisplayName("패치를 고정하지 않으면 최근 패치를 숫자로 비교해 높은 순으로 고른다")
    void candidates_WhenNotPinned_OrdersRecentPatchesNumericallyDescending() {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of("16.9", "16.10")));

        // when & then
        assertThat(new RuneRecommendationPatch(window, "").candidates()).containsExactly("16.10", "16.9");
    }

    @Test
    @DisplayName("최근 패치가 바뀌면 다음 조회부터 새 패치를 고른다")
    void candidates_WhenRecentPatchesReplaced_UsesNewPatches() {
        // given
        when(window.current())
                .thenReturn(new RecentPatchWindow(Set.of("16.9")))
                .thenReturn(new RecentPatchWindow(Set.of("16.10")));
        RuneRecommendationPatch recommendationPatch = new RuneRecommendationPatch(window, "");

        // when & then
        assertThat(recommendationPatch.candidates()).containsExactly("16.9");
        assertThat(recommendationPatch.candidates()).containsExactly("16.10");
    }

    @Test
    @DisplayName("최근 패치가 아직 없으면 후보가 없다")
    void candidates_WhenNoRecentPatches_ReturnsEmpty() {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of()));

        // when & then
        assertThat(new RuneRecommendationPatch(window, "").candidates()).isEmpty();
    }

    @Test
    @DisplayName("패치를 고정하면 최근 패치를 보지 않고 그 패치만 후보로 둔다")
    void candidates_WhenPinned_UsesPinnedPatchOnly() {
        // when & then
        assertThat(new RuneRecommendationPatch(window, " 16.19 ").candidates()).containsExactly("16.19");
        verifyNoInteractions(window);
    }
}
