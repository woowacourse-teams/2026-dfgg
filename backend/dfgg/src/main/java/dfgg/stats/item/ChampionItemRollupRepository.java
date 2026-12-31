package dfgg.stats.item;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChampionItemRollupRepository extends JpaRepository<ChampionItemRollup, Long>, ChampionItemRollupReader {

    Optional<ChampionItemRollup> findByChampionIdAndItemId(Integer championId, Long itemId);
}
