package dfgg.evaluation;

import dfgg.catalog.champion.ChampionDto;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.champion.ChampionRepository;
import dfgg.catalog.champion.ChampionService;
import dfgg.catalog.item.ItemService;
import dfgg.catalog.language.Language;
import dfgg.recommendation.candidate.CandidateGenerator;
import dfgg.recommendation.candidate.CandidateSource;
import dfgg.recommendation.candidate.CandidateTopK;
import dfgg.recommendation.candidate.CandidateUnion;
import dfgg.recommendation.candidate.GeneratorResult;
import dfgg.recommendation.candidate.RecommendationQuery;
import dfgg.recommendation.serving.NextItemRecommendationService;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationRequest;
import dfgg.recommendation.serving.dto.response.NextItemRecommendationResponse;
import dfgg.recommendation.serving.explanation.ChampionDirectory;
import dfgg.recommendation.serving.explanation.ChampionProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("evaluation")
@Tag("evaluation")
class EvidenceTest {
    @Autowired
    private ItemService itemService;

    @Autowired private NextItemRecommendationService service;
    @Autowired private ChampionService championService;
    @Autowired private ChampionRepository championRepository;
    @Autowired private List<CandidateGenerator> generators;
    @Autowired private CandidateTopK candidateTopK;

    private long idOf(String riotKey) {
        return championService.findChampionByName(riotKey).getChampionId();
    }

    @Test
    void probe() {
        List<String> allies = List.of("LeeSin", "Ahri", "Ezreal", "Karma");
        List<String> enemies = List.of("Darius", "Graves", "Viktor", "Jinx", "Lulu");

        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("Renekton", "TOP"), List.of(),
                allies.stream().map(name -> new ChampionDto(name, "MID")).toList(),
                enemies.stream().map(name -> new ChampionDto(name, "MID")).toList(),
                "PLATINUM", "16.16");
        NextItemRecommendationResponse response = service.recommendNextItem(request, Language.KO_KR);

        RecommendationQuery query = new RecommendationQuery(
                idOf("Renekton"), ChampionPosition.TOP, List.of(),
                allies.stream().map(this::idOf).toList(),
                enemies.stream().map(this::idOf).toList(),
                "PLATINUM", "16.16",
                itemService.findCoreItemIds().stream().map(Long::valueOf).collect(Collectors.toUnmodifiableSet()));

        List<GeneratorResult> results = new ArrayList<>();
        for (CandidateGenerator generator : generators) {
            results.add(generator.generate(query, candidateTopK.of(generator.source())));
        }
        CandidateUnion union = CandidateUnion.merge(results);

        ChampionDirectory directory = new ChampionDirectory(championRepository);
        Map<Long, ChampionProfile> profiles = directory.resolve(
                java.util.stream.Stream.concat(query.allyChampionIds().stream(),
                        query.enemyChampionIds().stream()).toList());

        System.out.println("CHECK>>> ===== 레넥톤 TOP =====");
        response.recommendedItems().forEach(item -> {
            System.out.println("CHECK>>> " + item.name() + " | " + item.description());
            for (CandidateSource source : List.of(CandidateSource.COUNTER, CandidateSource.ALLY_SYNERGY)) {
                union.candidateOf(item.id()).evidenceOf(source).ifPresent(evidence -> {
                    if (evidence.scoreByChampionId().isEmpty()) {
                        return;
                    }
                    String named = evidence.scoreByChampionId().entrySet().stream()
                            .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                            .map(e -> "%s %.2f".formatted(championLabel(profiles, e.getKey()), e.getValue()))
                            .reduce((a, b) -> a + ", " + b).orElse("");
                    System.out.println("CHECK>>>     " + source + ": " + named);
                });
            }
        });
    }

    /** 프로필이 없는 챔피언은 id를 그대로 보여 준다. */
    private static Object championLabel(Map<Long, ChampionProfile> profiles, Long championId) {
        if (!profiles.containsKey(championId)) {
            return championId;
        }
        return profiles.get(championId).name().get("ko-KR");
    }
}
