package dfgg.application.champion;

import dfgg.common.exception.ChampionNotFoundException;
import dfgg.domain.champion.Champion;
import dfgg.domain.champion.ChampionRepository;
import dfgg.domain.champion.ChampionTag;
import dfgg.infrastructure.external.client.DataDragonClient;
import dfgg.infrastructure.external.dto.ChampionResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class ChampionService {

    private final DataDragonClient dataDragonClient;
    private final ChampionRepository championRepository;
    private final ChampionImageService championImageService;
    private final ChampionNameIndex championNameIndex;

    public ChampionService(DataDragonClient dataDragonClient, ChampionRepository championRepository,
                           ChampionImageService championImageService, ChampionNameIndex championNameIndex) {
        this.dataDragonClient = dataDragonClient;
        this.championRepository = championRepository;
        this.championImageService = championImageService;
        this.championNameIndex = championNameIndex;
    }

    public void syncChampions() {
        ChampionResponse response = dataDragonClient.getChampions();

        boolean missingImage = response.data().entrySet().stream()
                .filter(entry -> !entry.getKey().startsWith("Jade_"))
                .anyMatch(entry -> entry.getValue().image() == null);
        if (missingImage) {
            throw new IllegalStateException("[Error] Data Dragon champion image metadata is missing");
        }

        List<Champion> champions = response.data().entrySet().stream()
                .filter(entry -> !entry.getKey().startsWith("Jade_"))
                .map(entry -> {
                    Long championId = Long.parseLong(entry.getValue().key());
                    Map<String, String> names = response.localizedName(entry.getKey());
                    championImageService.store(response.version(), response.dataVersion(),
                            entry.getKey(), entry.getValue().image().full());
                    return new Champion(
                            championId,
                            entry.getKey(),
                            names,
                            entry.getValue().tags().stream()
                                    .map(ChampionTag::from)
                                    .toList()
                    );
                })
                .toList();

        championRepository.saveAll(champions);
        // 이름이 바뀐 챔피언은 표에서 찾아져 DB 확인까지 가지 않으므로, 동기화 뒤엔 표를 버리고 새로 읽게 한다.
        championNameIndex.clear();
    }

    public Champion findChampionByName(String name) {
        if (name == null || name.isBlank()) {
            throw new ChampionNotFoundException("(빈 이름)");
        }
        String trimmed = name.trim();

        return championNameIndex.find(trimmed)
                .or(() -> findInDatabaseAndRefreshIndex(trimmed))
                .orElseThrow(() -> new ChampionNotFoundException(trimmed));
    }

    // 표를 만든 뒤 들어온 새 챔피언이면 DB에서 찾고 표를 다시 만든다. 모르는 이름이면 쿼리 두 번으로 끝난다.
    private Optional<Champion> findInDatabaseAndRefreshIndex(String name) {
        Optional<Champion> champion = championRepository.findByRiotKeyIgnoreCase(name)
                .or(() -> championRepository.findByNameIgnoreCase(name));
        champion.ifPresent(found -> championNameIndex.refresh());
        return champion;
    }
}
