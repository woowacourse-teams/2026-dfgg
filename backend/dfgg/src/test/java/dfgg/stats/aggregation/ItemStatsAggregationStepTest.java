package dfgg.stats.aggregation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.item.ItemStatsAggregationService;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ItemStatsAggregationStepTest {

    @Test
    @DisplayName("서빙 집계는 저장된 최근 패치로 돈다")
    void aggregate_UsesSavedRecentPatches() {
        // given
        ItemStatsAggregationService service = mock(ItemStatsAggregationService.class);
        RecentPatchReader recentPatches = mock(RecentPatchReader.class);
        RecentPatchWindow window = new RecentPatchWindow(Set.of("16.10", "16.9"));
        when(recentPatches.read(2)).thenReturn(window);

        // when
        new ItemStatsAggregationStep(service, recentPatches, 2).aggregate();

        // then
        verify(service).aggregate(window);
    }
}
