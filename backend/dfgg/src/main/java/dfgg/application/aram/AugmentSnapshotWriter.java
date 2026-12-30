package dfgg.application.aram;

import dfgg.catalog.patch.PatchVersion;
import dfgg.domain.aram.AugmentCatalog;
import dfgg.domain.aram.AugmentRepository;
import dfgg.domain.aram.ChampionAugment;
import dfgg.domain.aram.ChampionAugmentRepository;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 패치를 통째로 교체하고 최근 {@value #KEPT_PATCHES}개 패치만 남긴다. 중간에 실패하면 지운 데이터까지 되돌려 직전 데이터로 계속 응답한다.
 * <p>
 * 외부 호출과 아이콘 업로드가 DB 연결을 붙들지 않도록 트랜잭션을 저장에만 건다.
 */
@Service
public class AugmentSnapshotWriter {

    static final int KEPT_PATCHES = 2;

    private final AugmentRepository augmentRepository;
    private final ChampionAugmentRepository championAugmentRepository;

    public AugmentSnapshotWriter(AugmentRepository augmentRepository,
                                 ChampionAugmentRepository championAugmentRepository) {
        this.augmentRepository = augmentRepository;
        this.championAugmentRepository = championAugmentRepository;
    }

    @Transactional
    public void replace(String patch, AugmentCatalog catalog, List<ChampionAugment> championAugments) {
        augmentRepository.deleteByPatch(patch);
        augmentRepository.saveAll(catalog.augments());
        championAugmentRepository.saveAll(championAugments);
        deleteOlderPatches();
    }

    private void deleteOlderPatches() {
        augmentRepository.findDistinctPatches().stream()
                .sorted(Comparator.comparing(PatchVersion::of).reversed())
                .skip(KEPT_PATCHES)
                .forEach(augmentRepository::deleteByPatch);
    }
}
