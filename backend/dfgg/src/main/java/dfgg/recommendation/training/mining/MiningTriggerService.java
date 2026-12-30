package dfgg.recommendation.training.mining;

import dfgg.recommendation.training.embedding.EmbeddingRepository;
import dfgg.recommendation.training.embedding.TrainingConfig;
import dfgg.recommendation.training.sequence.MinedSequentialPatternRepository;
import dfgg.recommendation.training.sequence.SequentialPattern;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class MiningTriggerService {

    private final EmbeddingTrainingBatchService embeddingTrainingBatchService;
    private final SequentialPatternMiningBatchService sequentialPatternMiningBatchService;
    private final EmbeddingRepository embeddingRepository;
    private final MinedSequentialPatternRepository minedSequentialPatternRepository;

    public MiningTriggerService(
            EmbeddingTrainingBatchService embeddingTrainingBatchService,
            SequentialPatternMiningBatchService sequentialPatternMiningBatchService,
            EmbeddingRepository embeddingRepository,
            MinedSequentialPatternRepository minedSequentialPatternRepository
    ) {
        this.embeddingTrainingBatchService = embeddingTrainingBatchService;
        this.sequentialPatternMiningBatchService = sequentialPatternMiningBatchService;
        this.embeddingRepository = embeddingRepository;
        this.minedSequentialPatternRepository = minedSequentialPatternRepository;
    }

    public EmbeddingTrainingResult trainEmbeddings(double winWeight, TrainingConfig config, String algorithmVersion) {
        EmbeddingTrainingOutcome outcome = embeddingTrainingBatchService.trainFromMatchData(winWeight, config, algorithmVersion);
        long persistedCount = embeddingRepository.countByAlgorithmVersion(algorithmVersion);
        return new EmbeddingTrainingResult(
                persistedCount, algorithmVersion, outcome.matchCount(), outcome.windowCount(), outcome.trainingDurationMillis()
        );
    }

    public EmbeddingTrainingResult trainCounterEmbeddings(double winWeight, TrainingConfig config, String algorithmVersion) {
        EmbeddingTrainingOutcome outcome =
                embeddingTrainingBatchService.trainCounterEmbeddingsFromMatchData(winWeight, config, algorithmVersion);
        long persistedCount = embeddingRepository.countByAlgorithmVersion(algorithmVersion);
        return new EmbeddingTrainingResult(
                persistedCount, algorithmVersion, outcome.matchCount(), outcome.windowCount(), outcome.trainingDurationMillis()
        );
    }

    public SequentialPatternMiningResult mineSequentialPatterns(int minSupport, String algorithmVersion) {
        Map<MiningScope, List<SequentialPattern>> patternsByScope =
                sequentialPatternMiningBatchService.mineFromMatchData(minSupport, algorithmVersion);
        long persistedCount = minedSequentialPatternRepository.countByAlgorithmVersion(algorithmVersion);
        return new SequentialPatternMiningResult(patternsByScope.size(), persistedCount, algorithmVersion);
    }
}
