package dfgg.catalog.champion;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 챔피언 이름으로 챔피언을 찾는 메모리 표. 처음 찾을 때 전체 챔피언을 한 번 읽고 이후엔 DB에 가지 않는다.
 * <p>
 * 챔피언은 새 챔피언이 추가될 때 말고는 바뀌지 않는다. 표에 없는 이름의 DB 확인과 그 뒤 {@link #refresh()}는
 * 부르는 쪽({@link ChampionService})이 정한다.
 */
@Component
public class ChampionNameIndex {

    /** 게임 클라이언트는 변신한 챔피언을 라이엇 키와 다른 이름으로 알린다. 변신한 이름 → 라이엇 키(모두 소문자). */
    private static final Map<String, String> RIOT_KEY_BY_TRANSFORMED_NAME = Map.of("gnar big", "gnar");

    private final ChampionRepository championRepository;

    private volatile Names loaded;

    public ChampionNameIndex(ChampionRepository championRepository) {
        this.championRepository = championRepository;
    }

    public Optional<Champion> find(String name) {
        Names names = loaded;
        if (names == null) {
            names = load();
        }
        return names.find(name);
    }

    public synchronized void refresh() {
        loaded = Names.from(championRepository.findAllWithTags());
    }

    public void clear() {
        loaded = null;
    }

    // 첫 요청이 몰려도 읽기는 한 번이다. 기다린 요청은 먼저 만든 표를 받는다.
    private synchronized Names load() {
        if (loaded == null) {
            loaded = Names.from(championRepository.findAllWithTags());
        }
        return loaded;
    }

    /** 표는 통째로 바꾼다. 만든 뒤엔 바뀌지 않으므로 여러 요청이 잠금 없이 함께 읽는다. */
    private record Names(Map<String, Champion> byRiotKey, Map<String, Champion> byLocalizedName) {

        static Names from(List<Champion> champions) {
            Map<String, Champion> byRiotKey = new HashMap<>();
            Map<String, Champion> byLocalizedName = new HashMap<>();
            for (Champion champion : champions) {
                byRiotKey.put(key(champion.getRiotKey()), champion);
                champion.getName().values()
                        .forEach(localizedName -> byLocalizedName.putIfAbsent(key(localizedName), champion));
            }
            return new Names(Map.copyOf(byRiotKey), Map.copyOf(byLocalizedName));
        }

        Optional<Champion> find(String name) {
            String key = RIOT_KEY_BY_TRANSFORMED_NAME.getOrDefault(key(name), key(name));
            return Optional.ofNullable(byRiotKey.get(key))
                    .or(() -> Optional.ofNullable(byLocalizedName.get(key)));
        }

        private static String key(String name) {
            return name.trim().toLowerCase(Locale.ROOT);
        }
    }
}
