package dfgg.matchdata.normalization;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dfgg.catalog.rune.StatShards;
import dfgg.matchdata.normalization.rune.RunePage;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;

/** Match-v5 참가자의 perks. 주 계열과 보조 계열은 배열 순서가 아니라 description으로 구분한다. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MatchPerks(List<Style> styles, StatPerks statPerks) {

    private static final String PRIMARY_STYLE = "primaryStyle";
    private static final String SUB_STYLE = "subStyle";
    private static final int MISSING_STYLE_ID = 0;

    /** 보조 계열 ID가 0으로 온 경기가 있어, 그때만 고른 룬으로 계열을 찾는다. */
    public RunePage toRunePage(ToIntFunction<List<Integer>> styleFinder) {
        Style primary = styleOf(PRIMARY_STYLE);
        Style sub = styleOf(SUB_STYLE);
        if (statPerks == null) {
            throw new IllegalArgumentException("Raw Match 참가자의 파편(statPerks)이 없습니다.");
        }
        return new RunePage(primary.styleId(), primary.perkIds(), subStyleIdOf(sub, styleFinder), sub.perkIds(),
                statPerks.toStatShards());
    }

    private int subStyleIdOf(Style sub, ToIntFunction<List<Integer>> styleFinder) {
        if (sub.styleId() == MISSING_STYLE_ID) {
            return styleFinder.applyAsInt(sub.perkIds());
        }
        return sub.styleId();
    }

    private Style styleOf(String description) {
        if (styles == null) {
            throw new IllegalArgumentException("Raw Match 참가자의 룬 계열(styles)이 없습니다.");
        }
        return styles.stream()
                .filter(style -> description.equals(style.description()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Raw Match 참가자에 " + description + " 계열이 없습니다."));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Style(String description, Integer style, List<Selection> selections) {

        private int styleId() {
            if (style == null) {
                throw new IllegalArgumentException(description + " 계열 ID가 없습니다.");
            }
            return style;
        }

        private List<Integer> perkIds() {
            if (selections == null) {
                throw new IllegalArgumentException(description + " 계열의 룬 선택이 없습니다.");
            }
            List<Integer> perkIds = selections.stream()
                    .map(Selection::perk)
                    .toList();
            if (perkIds.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException(description + " 계열에 ID가 없는 룬이 있습니다.");
            }
            return perkIds;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Selection(Integer perk) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StatPerks(Integer offense, Integer flex, Integer defense) {

        private StatShards toStatShards() {
            if (offense == null || flex == null || defense == null) {
                throw new IllegalArgumentException("Raw Match 참가자의 파편 3줄 중 비어 있는 줄이 있습니다.");
            }
            return new StatShards(offense, flex, defense);
        }
    }
}
