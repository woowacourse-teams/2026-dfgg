package dfgg.application.recommend.component;

import dfgg.application.recommend.v3.ranker.GradientBoostedTrees;
import dfgg.catalog.champion.ChampionPositionNormalizer;
import dfgg.catalog.datadragon.DataDragonPurchaseItemCatalog;
import dfgg.catalog.datadragon.ItemResponse;
import dfgg.catalog.item.ItemInventory;
import dfgg.recommendation.component.ComponentCandidateGenerator;
import dfgg.recommendation.component.ComponentPolicyLookup;
import dfgg.recommendation.component.ComponentTargetPolicy;
import java.util.List;
import dfgg.application.recommend.context.CompositionFeatures;

/** Core 순서를 유지하며 (현재 상태, 목표 하나)마다 독립적으로 후보를 생성하고 순위를 매긴다. */
public final class ComponentRecommendationService {
    private final ComponentRanker ranker;
    private final ComponentPolicyLookup lookup;

    public ComponentRecommendationService(GradientBoostedTrees model) {
        this(model, ComponentPolicyLookup.disabled());
    }

    public ComponentRecommendationService(GradientBoostedTrees model, ComponentPolicyLookup lookup) {
        this(new ComponentRanker(model), lookup);
    }

    public ComponentRecommendationService(ComponentRanker ranker, ComponentPolicyLookup lookup) {
        this.lookup = lookup;
        this.ranker = ranker;
    }

    public List<TargetRecommendation> recommend(List<Integer> targetItemIds, ItemInventory inventory,
            long availableGold, long gameTimeMs, String position, String patch, ItemResponse response, CompositionFeatures composition) {
        return recommend(null, targetItemIds, inventory, availableGold, gameTimeMs, position, patch, response, composition);
    }

    public List<TargetRecommendation> recommend(Integer championId, List<Integer> targetItemIds, ItemInventory inventory,
            long availableGold, long gameTimeMs, String position, String patch, ItemResponse response, CompositionFeatures composition) {
        var normalizedPosition = new ChampionPositionNormalizer().normalize(position).orElse(null);
        var query = new ComponentRecommendationQuery(championId, targetItemIds, inventory, availableGold,
                gameTimeMs, normalizedPosition, patch, composition);
        return recommend(query, response);
    }

    public List<TargetRecommendation> recommend(ComponentRecommendationQuery query, ItemResponse response) {
        if (lookup.enabled() && query.championId() == null) throw new IllegalArgumentException("정책 추천에는 Champion ID가 필요합니다.");
        String version = response.catalogVersion();
        if (version == null || !version.matches("\\d+\\.\\d+\\.\\d+")
                || !version.substring(0, version.lastIndexOf('.')).equals(query.patch())) {
            throw new IllegalArgumentException("요청과 아이템 카탈로그의 패치가 다릅니다.");
        }
        var policies = lookup.evidenceFor(query.championId(), query.positionName());
        return query.targetItemIds().stream().map(id -> recommendTarget(id, query, response, policies)).toList();
    }

    private TargetRecommendation recommendTarget(int id, ComponentRecommendationQuery query, ItemResponse response,
            List<dfgg.recommendation.component.ComponentPolicyEvidence> policies) {
        var catalog = new DataDragonPurchaseItemCatalog(response.data());
        if (catalog.find(id).isEmpty()) return failure(id, Status.UNSUPPORTED_CATALOG_ITEM, "목표가 패치 카탈로그에 없습니다: " + id);
        try {
            new ComponentTargetPolicy(catalog).validate(id, query.inventory());
            var candidates = new ComponentCandidateGenerator(catalog).generate(policies, id, query.inventory(), query.availableGold());
            if (candidates.isEmpty()) {
                return failure(id, Status.NO_CANDIDATE, "목표 보유 또는 예산/슬롯 조건을 만족하는 후보가 없습니다.");
            }
            var ranked = ranker.rank(candidates, query.inventory(), id, catalog, response,
                    query.gameTimeMs(), query.positionName(), query.composition());
            return new TargetRecommendation(id, Status.OK, ranked, null);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            String reason = exception.getMessage();
            return failure(id, failureStatus(reason), reason);
        }
    }

    private Status failureStatus(String reason) {
        if (reason == null) {
            return Status.CALCULATION_FAILED;
        }
        if (reason.startsWith("UNSUPPORTED_TARGET_MECHANIC")) {
            return Status.UNSUPPORTED_TARGET_MECHANIC;
        }
        if (reason.startsWith("UNSUPPORTED_CATALOG_ITEM")) {
            return Status.UNSUPPORTED_CATALOG_ITEM;
        }
        if (reason.startsWith("UNSUPPORTED_TARGET_TYPE")) {
            return Status.UNSUPPORTED_TARGET_TYPE;
        }
        return Status.CALCULATION_FAILED;
    }

    private TargetRecommendation failure(int id, Status status, String reason) {
        return new TargetRecommendation(id, status, List.of(), reason);
    }

    public enum Status { OK, NO_CANDIDATE, UNSUPPORTED_CATALOG_ITEM, UNSUPPORTED_TARGET_MECHANIC, UNSUPPORTED_TARGET_TYPE, CALCULATION_FAILED }
    public record TargetRecommendation(int targetItemId, Status status, List<ScoredPurchase> rankedPurchases, String reason) {}
}
