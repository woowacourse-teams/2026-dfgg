package dfgg.matchdata.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dfgg.catalog.champion.Champion;
import dfgg.catalog.champion.ChampionRepository;
import dfgg.catalog.champion.ChampionTag;
import dfgg.catalog.datadragon.DataDragonClient;
import dfgg.catalog.datadragon.ItemData;
import dfgg.catalog.datadragon.ItemResponse;
import dfgg.catalog.item.Item;
import dfgg.catalog.item.ItemRepository;
import dfgg.matchdata.collection.player.Player;
import dfgg.matchdata.collection.player.PlayerRepository;
import dfgg.matchdata.collection.riot.RiotClient;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "local"})
class RiotMatchApiIntegrationTest {

    private static final String MATCH_ID = "KR_1234567890";
    private static final String RAW_DATA = "{\"info\":{\"participants\":[]}}";
    private static final String RAW_TIMELINE = "{\"info\":{\"frames\":[]}}";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RiotClient riotClient;

    @MockitoBean
    private DataDragonClient dataDragonClient;

    @Autowired
    private MatchCollectedPublisher matchCollectedPublisher;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RawMatchRepository rawMatchRepository;

    @Autowired
    private RawMatchTimelineRepository rawMatchTimelineRepository;

    @Autowired
    private ChampionRepository championRepository;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private PlayerRepository playerRepository;

    @Autowired
    private NormalizedMatchParticipantRepository normalizedRepository;

    @Autowired
    private RiotMatchSyncService riotMatchSyncService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM event_publication");
        jdbcTemplate.update("DELETE FROM normalized_match_participant_runes");
        jdbcTemplate.update("DELETE FROM normalized_match_participant_item_events");
        normalizedRepository.deleteAllInBatch();
        rawMatchTimelineRepository.deleteAllInBatch();
        rawMatchRepository.deleteAllInBatch();
        playerRepository.deleteAllInBatch();
        itemRepository.deleteAllInBatch();
        championRepository.deleteAllInBatch();
    }

    @Test
    void 매치_원본을_중복_호출과_중복_저장_없이_동기화한다() throws Exception {
        when(riotClient.getMatchIds("puuid-1", 0, 1)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(MATCH_ID);
        });
        when(riotClient.getRawMatch(MATCH_ID)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return RAW_DATA;
        });
        when(riotClient.getRawMatchTimeline(MATCH_ID)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return RAW_TIMELINE;
        });

        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-1"))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-1"))
                .andExpect(status().isNoContent());

        RawMatch saved = rawMatchRepository.findById(MATCH_ID).orElseThrow();
        assertThat(saved.getRawData()).isEqualTo(RAW_DATA);
        assertThat(rawMatchRepository.count()).isEqualTo(1);
        RawMatchTimeline savedTimeline = rawMatchTimelineRepository.findById(MATCH_ID).orElseThrow();
        assertThat(savedTimeline.getRawData()).isEqualTo(RAW_TIMELINE);
        assertThat(rawMatchTimelineRepository.count()).isEqualTo(1);
        verify(riotClient, times(2)).getMatchIds("puuid-1", 0, 1);
        verify(riotClient).getRawMatch(MATCH_ID);
        verify(riotClient).getRawMatchTimeline(MATCH_ID);
    }

    @Test
    void 잘못된_조회_범위는_요청을_거부한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-1")
                        .param("start", "-1")
                        .param("count", "0"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(riotClient);
    }

    @Test
    void 상위_트랜잭션이_있어도_Riot_API_호출_중에는_트랜잭션을_중단한다() {
        when(riotClient.getMatchIds("puuid-1", 0, 20)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(MATCH_ID);
        });
        when(riotClient.getRawMatch(MATCH_ID)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return RAW_DATA;
        });
        when(riotClient.getRawMatchTimeline(MATCH_ID)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return RAW_TIMELINE;
        });

        transactionTemplate.executeWithoutResult(status -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();

            riotMatchSyncService.syncMatches(List.of("puuid-1"), 0, 20);

            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        });

        assertThat(rawMatchRepository.existsById(MATCH_ID)).isTrue();
    }

    @Test
    void 지정한_플레이어만_동기화한다() throws Exception {
        when(riotClient.getMatchIds("puuid-2", 0, 1)).thenReturn(List.of(MATCH_ID));
        when(riotClient.getRawMatch(MATCH_ID)).thenReturn(RAW_DATA);
        when(riotClient.getRawMatchTimeline(MATCH_ID)).thenReturn(RAW_TIMELINE);

        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-2"))
                .andExpect(status().isNoContent());

        verify(riotClient, never()).getMatchIds("puuid-1", 0, 1);
        verify(riotClient).getMatchIds("puuid-2", 0, 1);
        verify(riotClient, never()).getMatchIds("puuid-3", 0, 1);
        assertThat(rawMatchRepository.existsById(MATCH_ID)).isTrue();
    }

    @Test
    void 관리자_정규화는_이벤트로_실행되고_Riot_API를_호출하지_않는다() throws Exception {
        saveNormalizableMatch();
        assertThat(normalizedRepository.count()).isZero();

        mockMvc.perform(post("/admin/riot/matches/normalize")
                        .param("tier", "PLATINUM"))
                .andExpect(status().isNoContent());

        await().untilAsserted(() -> assertThat(normalizedRepository.findByMatchId(MATCH_ID))
                .singleElement()
                .satisfies(participant -> {
                    assertThat(participant.getPuuid()).isEqualTo("puuid-1");
                    assertThat(participant.getTier()).isEqualTo("PLATINUM");
                }));
        awaitNoPublications();
        verifyNoInteractions(riotClient);
        assertThat(matchCollectedPublisher.publishPendingMatches("PLATINUM")).isZero();
    }

    @Test
    void 같은_이벤트를_두_번_처리해도_참가자와_룬과_구매가_늘지_않는다() {
        // given
        saveNormalizableMatch();
        transactionTemplate.executeWithoutResult(status ->
                eventPublisher.publishEvent(new MatchCollected(MATCH_ID, "PLATINUM")));
        awaitNoPublications();
        List<Integer> expected = List.of(1, 1, 1);
        assertThat(normalizedCounts()).isEqualTo(expected);

        // when
        transactionTemplate.executeWithoutResult(status ->
                eventPublisher.publishEvent(new MatchCollected(MATCH_ID, "PLATINUM")));
        awaitNoPublications();

        // then
        assertThat(normalizedCounts()).isEqualTo(expected);
    }

    /** 참가자 한 명이 아이템 하나를 산 경기의 원본과, 정규화에 필요한 기준 데이터를 저장한다. */
    private void saveNormalizableMatch() {
        championRepository.save(new Champion(
                1L,
                "Aatrox",
                Map.of("ko-KR", "아트록스"),
                List.of(ChampionTag.FIGHTER)
        ));
        itemRepository.save(new Item(3071L, Map.of("ko-KR", "칠흑의 양날 도끼"), null,
                List.of("3044", "3133"), List.of(), List.of()));
        playerRepository.save(new Player(
                "puuid-1",
                "KR",
                "PLATINUM",
                "I",
                Instant.parse("2026-08-23T00:00:00Z")
        ));
        rawMatchRepository.save(new RawMatch(MATCH_ID, """
                {"info":{"gameVersion":"16.15.1.1","queueId":420,"participants":[
                  {"puuid":"puuid-1","participantId":1,"championId":1,"teamId":100,
                   "teamPosition":"TOP","item0":3071,"win":true,
                   "perks":{"statPerks":{"offense":5005,"flex":5008,"defense":5001},"styles":[
                     {"description":"primaryStyle","style":8400,"selections":[
                       {"perk":8437},{"perk":8446},{"perk":8473},{"perk":8451}]},
                     {"description":"subStyle","style":8300,"selections":[{"perk":8304},{"perk":8345}]}]}}
                ]}}
                """));
        rawMatchTimelineRepository.save(new RawMatchTimeline(MATCH_ID, """
                {"metadata":{"matchId":"KR_1234567890","participants":["puuid-1"]},"info":{"frames":[
                  {"events":[
                    {"timestamp":100,"type":"ITEM_PURCHASED","participantId":1,"itemId":3071}
                  ]}
                ]}}
                """));
        ItemData blackCleaver = new ItemData("Black Cleaver", List.of(), List.of(), List.of("Damage"),
                Map.of("11", true), false, 3, new ItemData.Gold(3000, 3000, true), null, true, false);
        when(dataDragonClient.resolveItemDataVersionForPatch("16.15")).thenReturn("16.15.1");
        when(dataDragonClient.getItems("16.15.1"))
                .thenReturn(new ItemResponse("16.15", "16.15.1", Map.of("3071", blackCleaver)));
    }

    private void awaitNoPublications() {
        await().untilAsserted(() -> assertThat(count("event_publication")).isZero());
    }

    private List<Integer> normalizedCounts() {
        return List.of(count("normalized_match_participants"), count("normalized_match_participant_runes"),
                count("normalized_match_participant_item_events"));
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
