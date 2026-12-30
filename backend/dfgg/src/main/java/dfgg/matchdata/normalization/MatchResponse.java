package dfgg.matchdata.normalization;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record MatchResponse(
        MatchInfo info
) {
}
