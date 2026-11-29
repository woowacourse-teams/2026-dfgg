package dfgg.domain.itemstats;

import dfgg.domain.champion.ChampionPosition;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChampionItemStatsRepository extends JpaRepository<ChampionItemStats, Long> {

    Optional<ChampionItemStats> findByChampionIdAndPositionAndItemId(
            Integer championId, ChampionPosition position, Long itemId
    );

    List<ChampionItemStats> findByChampionId(Integer championId);

    List<ChampionItemStats> findByChampionIdAndPosition(Integer championId, ChampionPosition position);

    /** 추천 후보를 찾을 때 쓴다. 통계에 섞인 Core가 아닌 아이템을 읽지 않는다(#297). */
    List<ChampionItemStats> findByChampionIdAndPositionAndItemIdIn(
            Integer championId, ChampionPosition position, Collection<Long> itemIds);
}
