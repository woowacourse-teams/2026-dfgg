package dfgg.stats.item;

import dfgg.catalog.champion.ChampionPosition;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemMetaStatsRepository extends JpaRepository<ItemMetaStats, Long>, ItemMetaStatsReader {

    Optional<ItemMetaStats> findByPatchAndPositionAndItemId(
            String patch, ChampionPosition position, Long itemId
    );

    List<ItemMetaStats> findByPatchAndPosition(String patch, ChampionPosition position);
}
