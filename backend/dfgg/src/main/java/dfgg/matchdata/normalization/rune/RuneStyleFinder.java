package dfgg.matchdata.normalization.rune;

import dfgg.catalog.rune.Rune;
import dfgg.catalog.rune.RuneRepository;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Riot이 보조 계열 ID를 0으로 보낸 참가자의 계열을 고른 룬으로 찾는다. */
@Component
public class RuneStyleFinder {

    private final RuneRepository runeRepository;

    public RuneStyleFinder(RuneRepository runeRepository) {
        this.runeRepository = runeRepository;
    }

    /** 모든 룬이 같은 계열일 때만 정한다. 카탈로그에 없는 룬이 있으면 추측하지 않는다. */
    public int commonStyleOf(List<Integer> perkIds) {
        List<Rune> runes = runeRepository.findAllById(perkIds);
        List<Integer> styleIds = runes.stream()
                .map(Rune::treeId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (runes.size() != perkIds.size() || styleIds.size() != 1) {
            throw new IllegalArgumentException("고른 룬으로 보조 계열을 정할 수 없습니다: " + perkIds);
        }
        return styleIds.getFirst();
    }
}
