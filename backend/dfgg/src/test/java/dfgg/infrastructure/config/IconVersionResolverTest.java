package dfgg.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import dfgg.infrastructure.storage.IconFolderProbe.Presence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IconVersionResolverTest {

    private final List<String> checked = new ArrayList<>();

    private IconVersionResolver resolver(Map<String, Presence> folders) {
        Function<String, Presence> probe = version -> {
            checked.add(version);
            return folders.getOrDefault(version, Presence.MISSING);
        };
        return new IconVersionResolver(probe);
    }

    @Test
    @DisplayName("서빙 패치 아이콘 폴더가 있으면 그 패치를 쓴다")
    void resolve_WhenServingFolderExists_UseServingPatch() {
        var resolver = resolver(Map.of("16.24", Presence.EXISTS, "16.23", Presence.EXISTS));

        String version = resolver.resolve("16.24", List.of("16.22", "16.23", "16.24"), "16.18");

        assertThat(version).isEqualTo("16.24");
        assertThat(checked).containsExactly("16.24");
    }

    @Test
    @DisplayName("서빙 패치 폴더가 없으면 그보다 이전 패치 중 폴더가 있는 가장 최신 패치를 쓴다")
    void resolve_WhenServingFolderMissing_FallBackToNewestOlderFolder() {
        var resolver = resolver(Map.of("16.22", Presence.EXISTS, "16.9", Presence.EXISTS));

        String version = resolver.resolve("16.24", List.of("16.9", "16.22", "16.23", "16.24"), "16.18");

        assertThat(version).isEqualTo("16.22");
        assertThat(checked).containsExactly("16.24", "16.23", "16.22");
    }

    @Test
    @DisplayName("서빙 패치보다 새 패치는 후보로 보지 않는다")
    void resolve_IgnoresPatchesNewerThanServing() {
        var resolver = resolver(Map.of("16.25", Presence.EXISTS, "16.23", Presence.EXISTS));

        String version = resolver.resolve("16.24", List.of("16.23", "16.25"), "16.18");

        assertThat(version).isEqualTo("16.23");
        assertThat(checked).doesNotContain("16.25");
    }

    @Test
    @DisplayName("관측된 패치에 폴더가 하나도 없으면 설정의 riot.version 폴더를 쓴다")
    void resolve_WhenNoObservedFolder_UseConfiguredVersion() {
        var resolver = resolver(Map.of("16.18", Presence.EXISTS));

        String version = resolver.resolve("16.24", List.of("16.23", "16.24"), "16.18");

        assertThat(version).isEqualTo("16.18");
    }

    @Test
    @DisplayName("어디에도 폴더가 없으면 서빙 패치를 그대로 쓴다")
    void resolve_WhenNothingExists_KeepServingPatch() {
        var resolver = resolver(Map.of());

        String version = resolver.resolve("16.24", List.of("16.23", "16.24"), "16.18");

        assertThat(version).isEqualTo("16.24");
    }

    @Test
    @DisplayName("폴더가 있는지 알 수 없으면 더 찾지 않고 서빙 패치를 쓴다. 네트워크 오류로 멀쩡한 아이콘을 옛 패치로 바꾸지 않기 위해서다")
    void resolve_WhenPresenceUnknown_KeepServingPatch() {
        var resolver = resolver(Map.of("16.24", Presence.UNKNOWN, "16.23", Presence.EXISTS));

        String version = resolver.resolve("16.24", List.of("16.23", "16.24"), "16.18");

        assertThat(version).isEqualTo("16.24");
        assertThat(checked).containsExactly("16.24");
    }
}
