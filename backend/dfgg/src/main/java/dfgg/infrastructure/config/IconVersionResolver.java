package dfgg.infrastructure.config;

import dfgg.domain.match.PatchVersion;
import dfgg.infrastructure.storage.IconFolderProbe.Presence;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 아이콘 폴더 버전을 정한다. 서빙 패치 폴더가 없으면 그보다 이전 패치 중 폴더가 있는 가장 최신 패치로 물러난다.
 * 있는지 알 수 없으면 물러나지 않는다.
 */
public class IconVersionResolver {

    private static final Logger log = LoggerFactory.getLogger(IconVersionResolver.class);

    private final Function<String, Presence> probe;

    public IconVersionResolver(Function<String, Presence> probe) {
        this.probe = probe;
    }

    public String resolve(String servingPatch, Collection<String> observedPatches, String fallback) {
        for (String candidate : candidates(servingPatch, observedPatches, fallback)) {
            Presence presence = probe.apply(candidate);
            if (presence == Presence.UNKNOWN) {
                log.warn("아이콘 폴더를 확인하지 못해 서빙 패치 폴더를 씁니다: checked={}, serving={}", candidate, servingPatch);
                return servingPatch;
            }
            if (presence == Presence.EXISTS) {
                logFallback(candidate, servingPatch);
                return candidate;
            }
        }
        log.warn("아이콘 폴더가 하나도 없어 서빙 패치 폴더를 씁니다: serving={}", servingPatch);
        return servingPatch;
    }

    private List<String> candidates(String servingPatch, Collection<String> observedPatches, String fallback) {
        PatchVersion serving = PatchVersion.of(servingPatch);
        Stream<String> older = observedPatches.stream()
                .map(PatchVersion::of)
                .filter(patch -> patch.compareTo(serving) < 0)
                .sorted(Comparator.reverseOrder())
                .map(PatchVersion::value);
        return Stream.of(Stream.of(serving.value()), older, Stream.of(fallback))
                .flatMap(stream -> stream)
                .distinct()
                .toList();
    }

    private void logFallback(String chosen, String servingPatch) {
        if (!chosen.equals(servingPatch)) {
            log.warn("서빙 패치 아이콘 폴더가 없어 이전 패치 폴더를 씁니다: serving={}, icons={}", servingPatch, chosen);
        }
    }
}
