package dfgg.recommendation.training.mining;

import dfgg.catalog.item.Item;
import dfgg.catalog.item.ItemRepository;
import dfgg.matchdata.normalization.NormalizedMatchParticipant;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.recommendation.training.embedding.ChampionItemEmbeddingTrainer;
import dfgg.recommendation.training.embedding.Embedding;
import dfgg.recommendation.training.embedding.EmbeddingEntityType;
import dfgg.recommendation.training.embedding.EmbeddingRepository;
import dfgg.recommendation.training.embedding.TrainingConfig;
import dfgg.recommendation.training.embedding.Window;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

@Service
public class EmbeddingTrainingBatchService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingTrainingBatchService.class);

    private final NormalizedMatchParticipantRepository participantRepository;
    private final ItemRepository itemRepository;
    private final EmbeddingRepository embeddingRepository;
    private final MatchParticipantWindowBuilder windowBuilder;
    private final ChampionItemEmbeddingTrainer trainer;
    private final EntityManager entityManager;
    private final int matchPageSize;

    public EmbeddingTrainingBatchService(
            NormalizedMatchParticipantRepository participantRepository,
            ItemRepository itemRepository,
            EmbeddingRepository embeddingRepository,
            MatchParticipantWindowBuilder windowBuilder,
            ChampionItemEmbeddingTrainer trainer,
            EntityManager entityManager,
            @Value("${mining.batch.match-page-size}") int matchPageSize
    ) {
        this.participantRepository = participantRepository;
        this.itemRepository = itemRepository;
        this.embeddingRepository = embeddingRepository;
        this.windowBuilder = windowBuilder;
        this.trainer = trainer;
        this.entityManager = entityManager;
        this.matchPageSize = matchPageSize;
    }

    @Transactional
    public EmbeddingTrainingOutcome trainFromMatchData(double winWeight, TrainingConfig config, String algorithmVersion) {
        Assert.hasText(algorithmVersion, "algorithmVersion must not be blank");
        long startedAt = System.currentTimeMillis();

        List<Window> windows = new ArrayList<>();
        Set<Long> championIds = new HashSet<>();
        int matchCount = 0;

        int page = 0;
        Slice<String> matchIdPage;
        do {
            matchIdPage = participantRepository.findDistinctMatchIds(PageRequest.of(page, matchPageSize));
            List<String> matchIds = matchIdPage.getContent();
            if (!matchIds.isEmpty()) {
                List<NormalizedMatchParticipant> participants = participantRepository.findByMatchIdIn(matchIds);
                Map<String, List<NormalizedMatchParticipant>> byMatch = participants.stream()
                        .collect(Collectors.groupingBy(NormalizedMatchParticipant::getMatchId));
                for (List<NormalizedMatchParticipant> matchParticipants : byMatch.values()) {
                    windows.addAll(windowBuilder.buildMatchWindows(matchParticipants, winWeight));
                }
                for (NormalizedMatchParticipant participant : participants) {
                    championIds.add(Long.valueOf(participant.getChampionId()));
                }
                matchCount += matchIds.size();
                entityManager.clear();
            }
            page++;
        } while (matchIdPage.hasNext());

        List<Item> items = itemRepository.findAll();
        windows.addAll(windowBuilder.buildContentContextWindows(items));

        Map<String, double[]> embeddings = trainer.train(windows, config);
        persist(embeddings, championIds, items, algorithmVersion);

        long trainingDurationMillis = System.currentTimeMillis() - startedAt;
        log.info(
                "Embedding training completed: algorithmVersion={}, matchCount={}, windowCount={}, durationMs={}",
                algorithmVersion, matchCount, windows.size(), trainingDurationMillis
        );
        return new EmbeddingTrainingOutcome(embeddings, matchCount, windows.size(), trainingDurationMillis);
    }

    @Transactional
    public EmbeddingTrainingOutcome trainCounterEmbeddingsFromMatchData(
            double winWeight, TrainingConfig config, String algorithmVersion
    ) {
        Assert.hasText(algorithmVersion, "algorithmVersion must not be blank");
        long startedAt = System.currentTimeMillis();

        ItemFrequencyWeights itemFrequencyWeights = itemFrequencyWeights();

        List<Window> windows = new ArrayList<>();
        Set<Long> championIds = new HashSet<>();
        int matchCount = 0;

        int page = 0;
        Slice<String> matchIdPage;
        do {
            matchIdPage = participantRepository.findDistinctMatchIds(PageRequest.of(page, matchPageSize));
            List<String> matchIds = matchIdPage.getContent();
            if (!matchIds.isEmpty()) {
                List<NormalizedMatchParticipant> participants = participantRepository.findByMatchIdIn(matchIds);
                Map<String, List<NormalizedMatchParticipant>> byMatch = participants.stream()
                        .collect(Collectors.groupingBy(NormalizedMatchParticipant::getMatchId));
                for (List<NormalizedMatchParticipant> matchParticipants : byMatch.values()) {
                    windows.addAll(windowBuilder.buildCounterWindows(matchParticipants, winWeight, itemFrequencyWeights));
                }
                for (NormalizedMatchParticipant participant : participants) {
                    championIds.add(Long.valueOf(participant.getChampionId()));
                }
                matchCount += matchIds.size();
                entityManager.clear();
            }
            page++;
        } while (matchIdPage.hasNext());

        List<Item> items = itemRepository.findAll();
        Map<String, double[]> embeddings = trainer.train(windows, config);
        persist(embeddings, championIds, items, algorithmVersion);

        long trainingDurationMillis = System.currentTimeMillis() - startedAt;
        log.info(
                "Counter embedding training completed: algorithmVersion={}, matchCount={}, windowCount={}, durationMs={}",
                algorithmVersion, matchCount, windows.size(), trainingDurationMillis
        );
        return new EmbeddingTrainingOutcome(embeddings, matchCount, windows.size(), trainingDurationMillis);
    }

    private ItemFrequencyWeights itemFrequencyWeights() {
        Map<String, Long> occurrenceCountByItem = new HashMap<>();
        for (Object[] row : participantRepository.countItemOccurrences()) {
            occurrenceCountByItem.put(String.valueOf(row[0]), ((Number) row[1]).longValue());
        }
        return ItemFrequencyWeights.from(occurrenceCountByItem, participantRepository.count());
    }

    private void persist(
            Map<String, double[]> embeddings,
            Set<Long> championIds,
            List<Item> items,
            String algorithmVersion
    ) {
        Set<Long> itemIds = items.stream()
                .map(Item::getItemId)
                .collect(Collectors.toSet());

        LocalDateTime trainedAt = LocalDateTime.now();
        List<Embedding> toSave = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : embeddings.entrySet()) {
            EmbeddingEntityType entityType = classify(entry.getKey(), championIds, itemIds);
            if (entityType == null) {
                continue;
            }
            toSave.add(new Embedding(
                    entityType,
                    Long.valueOf(entry.getKey()),
                    algorithmVersion,
                    Arrays.stream(entry.getValue()).boxed().toList(),
                    trainedAt
            ));
        }

        embeddingRepository.deleteByAlgorithmVersion(algorithmVersion);
        embeddingRepository.flush();
        embeddingRepository.saveAll(toSave);
    }

    private EmbeddingEntityType classify(String token, Set<Long> championIds, Set<Long> itemIds) {
        Long entityId;
        try {
            entityId = Long.valueOf(token);
        } catch (NumberFormatException exception) {
            return null;
        }
        if (championIds.contains(entityId)) {
            return EmbeddingEntityType.CHAMPION;
        }
        if (itemIds.contains(entityId)) {
            return EmbeddingEntityType.ITEM;
        }
        return null;
    }
}
