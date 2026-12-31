package dfgg.stats.item;

import dfgg.catalog.champion.ChampionPosition;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ChampionItemStatsRepository extends JpaRepository<ChampionItemStats, Long>, ChampionItemStatsReader {

    Optional<ChampionItemStats> findByChampionIdAndPositionAndItemId(
            Integer championId, ChampionPosition position, Long itemId
    );

    List<ChampionItemStats> findByChampionId(Integer championId);

    @Override
    @Query("""
            SELECT new dfgg.stats.item.ChampionPositionGameCount(
                       s.championId, s.position, max(s.championGameCountAll))
            FROM ChampionItemStats s
            GROUP BY s.championId, s.position
            ORDER BY max(s.championGameCountAll) DESC, s.championId, s.position
            """)
    List<ChampionPositionGameCount> findGameCountsByChampionPosition();
}
