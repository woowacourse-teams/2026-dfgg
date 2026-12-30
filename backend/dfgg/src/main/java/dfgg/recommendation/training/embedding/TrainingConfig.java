package dfgg.recommendation.training.embedding;

public record TrainingConfig(
        int dimensions,
        int negativeSamples,
        int epochs,
        double learningRate,
        long randomSeed
) {

}
