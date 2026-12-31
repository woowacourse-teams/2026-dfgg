package dfgg.matchdata.normalization.rune;

import java.util.List;

/**
 * 한 경기의 룬 정규화 결과.
 *
 * @param savedRunes 저장한 참가자 룬 수
 * @param failures   룬을 읽지 못해 저장하지 않은 참가자와 이유
 */
public record RuneNormalizationResult(int savedRunes, List<String> failures) {

    public RuneNormalizationResult {
        failures = List.copyOf(failures);
    }

    public boolean hasFailures() {
        return !failures.isEmpty();
    }
}
