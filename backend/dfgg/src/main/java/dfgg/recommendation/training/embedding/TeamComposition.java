package dfgg.recommendation.training.embedding;

import java.util.List;

public record TeamComposition(
        List<String> championTokens,
        boolean win
) {

}
