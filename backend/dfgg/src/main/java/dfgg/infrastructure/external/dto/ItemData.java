package dfgg.infrastructure.external.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ItemData(
        String name,
        List<String> from,
        List<String> into,
        List<String> tags,
        Map<String, Boolean> maps,
        Boolean consumed,
        Integer depth,
        Gold gold,
        Image image,
        Boolean inStore,
        Boolean hideFromAll,
        Integer stacks,
        Map<String, Double> stats
) {

    public ItemData(String name, List<String> from, List<String> into, List<String> tags,
                    Map<String, Boolean> maps, Boolean consumed, Integer depth, Gold gold,
                    Image image, Boolean inStore, Boolean hideFromAll, Integer stacks) {
        this(name, from, into, tags, maps, consumed, depth, gold, image, inStore, hideFromAll, stacks, null);
    }

    public ItemData(String name, List<String> from, List<String> into, List<String> tags,
                    Map<String, Boolean> maps, Boolean consumed, Integer depth, Gold gold,
                    Image image, Boolean inStore, Boolean hideFromAll) {
        this(name, from, into, tags, maps, consumed, depth, gold, image, inStore, hideFromAll, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Gold(Integer base, Integer total, Boolean purchasable) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Image(String full) {
    }

    public ItemData(String name, List<String> from, List<String> into, List<String> tags,
                    Map<String, Boolean> maps, Boolean consumed, Integer depth, Map<String, Integer> gold) {
        this(name, from, into, tags, maps, consumed, depth,
                goldOf(gold),
                null, null, null);
    }

    public ItemData(
            String name,
            List<String> from,
            List<String> into,
            List<String> tags,
            Map<String, Boolean> maps,
            Boolean consumed,
            Integer depth
    ) {
        this(name, from, into, tags, maps, consumed, depth, null);
    }

    public ItemData(String name, List<String> from, List<String> into) {
        this(name, from, into, null, null, null, null, null);
    }

    public ItemData(
            String name,
            List<String> from,
            List<String> into,
            List<String> tags,
            Map<String, Boolean> maps,
            Boolean consumed
    ) {
        this(name, from, into, tags, maps, consumed, null, null);
    }

    private static Gold goldOf(Map<String, Integer> gold) {
        if (gold == null) {
            return null;
        }
        return new Gold(gold.get("base"), gold.get("total"), null);
    }
}
