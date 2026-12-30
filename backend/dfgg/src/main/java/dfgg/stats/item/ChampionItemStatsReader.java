package dfgg.stats.item;

import dfgg.catalog.champion.ChampionPosition;
import java.util.Collection;
import java.util.List;

/** 다른 모듈에 공개하는 챔피언별 아이템 통계 조회. */
public interface ChampionItemStatsReader {

    List<ChampionItemStats> findByChampionIdAndPosition(Integer championId, ChampionPosition position);

    /** 추천 후보를 찾을 때 쓴다. 통계에 섞인 Core가 아닌 아이템을 읽지 않는다(#297). */
    List<ChampionItemStats> findByChampionIdAndPositionAndItemIdIn(
            Integer championId, ChampionPosition position, Collection<Long> itemIds);

    /** 판 수가 많은 챔피언, 포지션부터. Build 캐시 워밍업이 어디부터 채울지 정할 때 쓴다. */
    List<ChampionPositionGameCount> findGameCountsByChampionPosition();
}
