package dfgg.catalog.champion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ChampionNameIndexTest {

    private static final Champion WUKONG = new Champion(
            62L, "MonkeyKing", Map.of("ko-KR", "오공", "en-US", "Wukong"), List.of(ChampionTag.FIGHTER));
    private static final Champion AHRI = new Champion(
            103L, "Ahri", Map.of("ko-KR", "아리", "en-US", "Ahri"), List.of(ChampionTag.MAGE));

    private static final Champion GNAR = new Champion(
            150L, "Gnar", Map.of("ko-KR", "나르", "en-US", "Gnar"), List.of(ChampionTag.FIGHTER));

    @Mock
    private ChampionRepository championRepository;

    @InjectMocks
    private ChampionNameIndex championNameIndex;

    @ParameterizedTest
    @ValueSource(strings = {"MonkeyKing", " monkeyking ", "Wukong", "WUKONG", "오공", " 오공 "})
    @DisplayName("라이엇 키와 언어별 이름 모두 대소문자와 앞뒤 공백을 무시하고 찾는다")
    void find_WhenNameMatchesRiotKeyOrLocalizedName_ReturnsChampion(String name) {
        // given
        when(championRepository.findAllWithTags()).thenReturn(List.of(WUKONG, AHRI));

        // when & then
        assertThat(championNameIndex.find(name)).containsSame(WUKONG);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Gnar Big", " gnar big "})
    @DisplayName("변신한 나르의 이름으로도 나르를 찾는다")
    void find_WhenNameIsMegaGnar_ReturnsGnar(String name) {
        // given
        when(championRepository.findAllWithTags()).thenReturn(List.of(WUKONG, GNAR));

        // when & then
        assertThat(championNameIndex.find(name)).containsSame(GNAR);
    }

    @Test
    @DisplayName("여러 번 찾아도 챔피언 목록은 처음 한 번만 읽는다")
    void find_WhenCalledRepeatedly_LoadsChampionsOnce() {
        // given
        when(championRepository.findAllWithTags()).thenReturn(List.of(WUKONG, AHRI));

        // when
        championNameIndex.find("오공");
        championNameIndex.find("아리");
        championNameIndex.find("Ahri");

        // then
        verify(championRepository, times(1)).findAllWithTags();
    }

    @Test
    @DisplayName("라이엇 키와 다른 챔피언의 이름이 겹치면 라이엇 키 쪽을 돌려준다")
    void find_WhenRiotKeyAndLocalizedNameCollide_PrefersRiotKey() {
        // given
        Champion byRiotKey = new Champion(1L, "Same", Map.of("ko-KR", "가"), List.of());
        Champion byName = new Champion(2L, "Other", Map.of("en-US", "same"), List.of());
        when(championRepository.findAllWithTags()).thenReturn(List.of(byName, byRiotKey));

        // when & then
        assertThat(championNameIndex.find("same")).containsSame(byRiotKey);
    }

    @Test
    @DisplayName("표에 없는 이름이면 목록을 다시 읽지 않고 빈 값을 돌려준다")
    void find_WhenNameIsUnknown_ReturnsEmptyWithoutReloading() {
        // given
        when(championRepository.findAllWithTags()).thenReturn(List.of(WUKONG));

        // when
        championNameIndex.find("없는 챔피언");

        // then
        assertThat(championNameIndex.find("없는 챔피언")).isEmpty();
        verify(championRepository, times(1)).findAllWithTags();
    }

    @Test
    @DisplayName("다시 만들면 새로 들어온 챔피언도 찾는다")
    void refresh_WhenChampionAddedAfterLoad_FindsNewChampion() {
        // given
        when(championRepository.findAllWithTags())
                .thenReturn(List.of(WUKONG))
                .thenReturn(List.of(WUKONG, AHRI));
        assertThat(championNameIndex.find("아리")).isEmpty();

        // when
        championNameIndex.refresh();

        // then
        assertThat(championNameIndex.find("아리")).containsSame(AHRI);
    }

    @Test
    @DisplayName("비우면 다음에 찾을 때 목록을 새로 읽는다")
    void clear_WhenCalled_ReloadsOnNextFind() {
        // given
        when(championRepository.findAllWithTags()).thenReturn(List.of(WUKONG));
        championNameIndex.find("오공");

        // when
        championNameIndex.clear();
        championNameIndex.find("오공");

        // then
        verify(championRepository, times(2)).findAllWithTags();
    }
}
