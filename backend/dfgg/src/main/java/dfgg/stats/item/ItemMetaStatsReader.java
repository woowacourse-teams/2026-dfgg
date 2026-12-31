package dfgg.stats.item;

import dfgg.catalog.champion.ChampionPosition;
import java.util.List;

/** 다른 모듈에 공개하는 패치별 아이템 통계 조회. */
public interface ItemMetaStatsReader {

    /** 패치 delta feature의 원천 — 한 아이템의 패치별 계열. 정렬은 호출자가 PatchVersion으로 한다. */
    List<ItemMetaStats> findByPositionAndItemId(ChampionPosition position, Long itemId);
}
