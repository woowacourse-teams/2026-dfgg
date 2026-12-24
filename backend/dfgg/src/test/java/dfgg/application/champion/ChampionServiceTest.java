package dfgg.application.champion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dfgg.common.exception.ChampionNotFoundException;
import dfgg.domain.champion.Champion;
import dfgg.domain.champion.ChampionRepository;
import dfgg.domain.champion.ChampionTag;
import dfgg.infrastructure.external.client.DataDragonClient;
import dfgg.infrastructure.external.dto.ChampionData;
import dfgg.infrastructure.external.dto.ChampionResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ChampionServiceTest {

    @Mock
    private DataDragonClient dataDragonClient;

    @Mock
    private ChampionRepository championRepository;

    @Mock
    private ChampionImageService championImageService;

    @Mock
    private ChampionNameIndex championNameIndex;

    @InjectMocks
    private ChampionService championService;

    private ChampionResponse response(String version, String dataVersion, Map<String, ChampionData> data) {
        Map<String, String> englishNames = new java.util.HashMap<>();
        data.keySet().forEach(id -> englishNames.put(id, id));
        return new ChampionResponse(version, dataVersion, data, englishNames);
    }

    @Test
    void 데이터_드래곤_응답을_챔피언으로_변환해_저장한다() {
        // given
        ChampionResponse response = response("16.15", "16.15.1", Map.of(
                "Aatrox", new ChampionData(
                        "266",
                        "아트록스",
                        List.of("Fighter", "Tank"), new ChampionData.Image("Aatrox.png")
                )
        ));
        when(dataDragonClient.getChampions()).thenReturn(response);


        // when
        championService.syncChampions();

        // then
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Champion>> captor = ArgumentCaptor.forClass(List.class);
        verify(championRepository).saveAll(captor.capture());
        verify(championImageService).store("16.15", "16.15.1", "Aatrox", "Aatrox.png");

        assertThat(captor.getValue()).singleElement().satisfies(champion -> {
            assertThat(champion.getChampionId()).isEqualTo(266L);
            assertThat(champion.getRiotKey()).isEqualTo("Aatrox");
            assertThat(champion.getName()).isEqualTo(Map.of("ko-KR", "아트록스", "en-US", "Aatrox"));
            assertThat(champion.getChampionTags())
                    .containsExactly(ChampionTag.FIGHTER, ChampionTag.TANK);
        });
    }

    @Test
    void 데이터_드래곤_조회가_실패하면_저장하지_않는다() {
        // given
        IllegalStateException exception = new IllegalStateException("API failure");
        when(dataDragonClient.getChampions()).thenThrow(exception);

        // when & then
        assertThatThrownBy(championService::syncChampions)
                .isSameAs(exception);
        verifyNoInteractions(championRepository);
    }

    @Test
    void 챔피언_ID가_숫자가_아니면_저장하지_않는다() {
        // given
        ChampionResponse response = response("16.15", "16.15.1", Map.of(
                "Aatrox", new ChampionData(
                        "invalid-id",
                        "아트록스",
                        List.of("Fighter"), new ChampionData.Image("Aatrox.png")
                )
        ));
        when(dataDragonClient.getChampions()).thenReturn(response);

        // when & then
        assertThatThrownBy(championService::syncChampions)
                .isInstanceOf(NumberFormatException.class);
        verifyNoInteractions(championRepository);
    }

    @Test
    void 이미지_업로드가_실패하면_DB에_저장하지_않는다() {
        when(dataDragonClient.getChampions()).thenReturn(response("16.15", "16.15.1", Map.of(
                "Aatrox", new ChampionData("266", "아트록스", List.of("Fighter"),
                        new ChampionData.Image("Aatrox.png")))));
        org.mockito.Mockito.doThrow(new IllegalStateException("S3 failure"))
                .when(championImageService).store("16.15", "16.15.1", "Aatrox", "Aatrox.png");
        assertThatThrownBy(championService::syncChampions).hasMessage("S3 failure");
        verifyNoInteractions(championRepository);
    }

    @Test
    void Jade_챔피언은_이미지를_수집하지_않는다() {
        when(dataDragonClient.getChampions()).thenReturn(response("16.15", "16.15.1", Map.of(
                "Jade_Test", new ChampionData("1", "제외", List.of("Fighter")))));
        championService.syncChampions();
        verifyNoInteractions(championImageService);
        verify(championRepository).saveAll(List.of());
    }

    @Test
    void 라이엇_키로_챔피언을_찾는다() {
        // given
        Champion champion = new Champion(266L, "Aatrox", Map.of("ko-KR", "아트록스"), List.of(ChampionTag.FIGHTER));
        when(championNameIndex.find("Aatrox")).thenReturn(Optional.of(champion));

        // when
        Champion foundChampion = championService.findChampionByName("  Aatrox  ");

        // then
        assertThat(foundChampion).isSameAs(champion);
    }

    @Test
    void 한글_표시_이름으로_챔피언을_찾는다() {
        // given
        Champion champion = new Champion(
                897L,
                "KSante",
                Map.of("ko-KR", "크산테"),
                List.of(ChampionTag.TANK, ChampionTag.FIGHTER)
        );
        when(championNameIndex.find("크산테")).thenReturn(Optional.of(champion));

        // when
        Champion foundChampion = championService.findChampionByName("  크산테  ");

        // then
        assertThat(foundChampion).isSameAs(champion);
    }

    @Test
    void 챔피언_이름이_비어_있으면_예외가_발생한다() {
        assertThatThrownBy(() -> championService.findChampionByName(" "))
                .isInstanceOf(ChampionNotFoundException.class)
                .hasMessageContaining("빈 이름");

        verifyNoInteractions(championRepository, dataDragonClient, championNameIndex);
    }

    @Test
    void 챔피언을_찾을_수_없으면_예외가_발생한다() {
        // given
        when(championRepository.findByRiotKeyIgnoreCase("Unknown"))
                .thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> championService.findChampionByName("Unknown"))
                .isInstanceOf(ChampionNotFoundException.class)
                .hasMessageContaining("Unknown");
    }
    @Test
    @DisplayName("동기화로 챔피언을 저장하면 이름 표를 비운다")
    void syncChampions_WhenChampionsSaved_ClearsNameIndex() {
        // given
        when(dataDragonClient.getChampions()).thenReturn(response("16.15", "16.15.1", Map.of(
                "Aatrox", new ChampionData("266", "아트록스", List.of("Fighter"),
                        new ChampionData.Image("Aatrox.png")))));

        // when
        championService.syncChampions();

        // then
        verify(championNameIndex).clear();
    }

    @Test
    @DisplayName("동기화가 저장 전에 실패하면 이름 표를 그대로 둔다")
    void syncChampions_WhenImageUploadFails_KeepsNameIndex() {
        // given
        when(dataDragonClient.getChampions()).thenReturn(response("16.15", "16.15.1", Map.of(
                "Aatrox", new ChampionData("266", "아트록스", List.of("Fighter"),
                        new ChampionData.Image("Aatrox.png")))));
        org.mockito.Mockito.doThrow(new IllegalStateException("S3 failure"))
                .when(championImageService).store("16.15", "16.15.1", "Aatrox", "Aatrox.png");

        // when & then
        assertThatThrownBy(championService::syncChampions).hasMessage("S3 failure");
        verifyNoInteractions(championNameIndex);
    }

    @Test
    @DisplayName("이름 표에 있는 챔피언은 이름으로 DB를 조회하지 않는다")
    void findChampionByName_WhenIndexHasChampion_DoesNotQueryDatabaseByName() {
        // given
        Champion champion = new Champion(103L, "Ahri", Map.of("ko-KR", "아리"), List.of(ChampionTag.MAGE));
        when(championNameIndex.find("아리")).thenReturn(Optional.of(champion));

        // when
        championService.findChampionByName("아리");

        // then
        verify(championRepository, never()).findByRiotKeyIgnoreCase(any());
        verify(championRepository, never()).findByNameIgnoreCase(any());
    }

    @Test
    @DisplayName("이름 표에 없고 DB에만 있는 챔피언은 돌려주고 이름 표를 다시 만든다")
    void findChampionByName_WhenOnlyDatabaseHasChampion_ReturnsItAndRefreshesIndex() {
        // given
        Champion newChampion = new Champion(999L, "Newbie", Map.of("ko-KR", "신챔"), List.of(ChampionTag.MAGE));
        when(championNameIndex.find("신챔")).thenReturn(Optional.empty());
        when(championRepository.findByRiotKeyIgnoreCase("신챔")).thenReturn(Optional.empty());
        when(championRepository.findByNameIgnoreCase("신챔")).thenReturn(Optional.of(newChampion));

        // when
        Champion foundChampion = championService.findChampionByName("신챔");

        // then
        assertThat(foundChampion).isSameAs(newChampion);
        verify(championNameIndex).refresh();
    }

    @Test
    @DisplayName("이름 표와 DB 어디에도 없으면 이름 쿼리 두 번만 내고 예외를 던진다")
    void findChampionByName_WhenNowhereHasChampion_ThrowsAfterTwoQueriesWithoutRefresh() {
        // given
        when(championNameIndex.find("Unknown")).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> championService.findChampionByName("Unknown"))
                .isInstanceOf(ChampionNotFoundException.class);
        verify(championRepository).findByRiotKeyIgnoreCase("Unknown");
        verify(championRepository).findByNameIgnoreCase("Unknown");
        verify(championNameIndex, never()).refresh();
    }

    @Test
    void 영문_이름_누락시_이미지와_DB를_저장하지_않는다() {
        when(dataDragonClient.getChampions()).thenReturn(new ChampionResponse(
                "16.18", "16.18.1", Map.of("Aatrox", new ChampionData("266", "아트록스", List.of("Fighter"), new ChampionData.Image("Aatrox.png"))), Map.of()));
        assertThatThrownBy(championService::syncChampions).hasMessageContaining("영문 이름이 없습니다");
        verifyNoInteractions(championRepository, championImageService);
    }
}
