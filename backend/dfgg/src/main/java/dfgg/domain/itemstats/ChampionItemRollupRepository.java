package dfgg.domain.itemstats;

import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChampionItemRollupRepository extends JpaRepository<ChampionItemRollup, Long> {

    Optional<ChampionItemRollup> findByChampionIdAndItemId(Integer championId, Long itemId);

    java.util.List<ChampionItemRollup> findByChampionId(Integer championId);

    /** 추천 후보를 찾을 때 쓴다. 통계에 섞인 Core가 아닌 아이템을 읽지 않는다(#297). */
    java.util.List<ChampionItemRollup> findByChampionIdAndItemIdIn(Integer championId, Collection<Long> itemIds);
}
