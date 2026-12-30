package dfgg.stats.item;

import java.util.Collection;
import java.util.List;

/** 다른 모듈에 공개하는, 포지션을 합친 챔피언별 아이템 통계 조회. */
public interface ChampionItemRollupReader {

    List<ChampionItemRollup> findByChampionId(Integer championId);

    /** 추천 후보를 찾을 때 쓴다. 통계에 섞인 Core가 아닌 아이템을 읽지 않는다(#297). */
    List<ChampionItemRollup> findByChampionIdAndItemIdIn(Integer championId, Collection<Long> itemIds);
}
