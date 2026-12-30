package dfgg.domain.itemstats;

import dfgg.catalog.champion.ChampionPosition;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;

public interface ItemMetaStatsRepository extends JpaRepository<ItemMetaStats, Long> {

    Optional<ItemMetaStats> findByPatchAndPositionAndItemId(
            String patch, ChampionPosition position, Long itemId
    );

    /** 패치 delta feature의 원천 — 한 아이템의 패치별 계열. 정렬은 호출자가 PatchVersion으로 한다. */
    List<ItemMetaStats> findByPositionAndItemId(ChampionPosition position, Long itemId);

    List<ItemMetaStats> findByPatchAndPosition(String patch, ChampionPosition position);
}
