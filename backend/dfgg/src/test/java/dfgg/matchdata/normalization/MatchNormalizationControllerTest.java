package dfgg.matchdata.normalization;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dfgg.matchdata.normalization.purchase.StoredParticipantItemPurchaseNormalizationService;
import dfgg.matchdata.normalization.rune.ParticipantRuneNormalizationBatchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MatchNormalizationControllerTest {

    private StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService;
    private ParticipantRuneNormalizationBatchService runeNormalizationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        purchaseNormalizationService = mock(StoredParticipantItemPurchaseNormalizationService.class);
        runeNormalizationService = mock(ParticipantRuneNormalizationBatchService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new MatchNormalizationController(purchaseNormalizationService,
                        runeNormalizationService, mock(MatchRenormalizationService.class)))
                .build();
    }

    @Test
    void 관리자_구매_정규화를_매개변수_없이_즉시_실행한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/purchases/normalize"))
                .andExpect(status().isOk());

        verify(purchaseNormalizationService).normalizeAll();
    }

    @Test
    void 관리자_구매_정규화를_패치와_커서로_배치_실행한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/purchases/normalize/patch")
                        .param("patch", "16.19")
                        .param("afterMatchId", "KR_1")
                        .param("limit", "500"))
                .andExpect(status().isOk());

        verify(purchaseNormalizationService).normalizePatch("16.19", "KR_1", 500);
    }

    @Test
    void 패치_구매_정규화는_limit이_없으면_거부한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/purchases/normalize/patch")
                        .param("patch", "16.19"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(purchaseNormalizationService);
    }

    @Test
    void 관리자_룬_정규화를_패치와_커서로_배치_실행한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/runes/normalize/patch")
                        .param("patch", "16.19")
                        .param("afterMatchId", "KR_1")
                        .param("limit", "500"))
                .andExpect(status().isOk());

        verify(runeNormalizationService).normalizePatch("16.19", "KR_1", 500);
    }

    @Test
    void 패치_룬_정규화는_limit이_없으면_거부한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/runes/normalize/patch")
                        .param("patch", "16.19"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(runeNormalizationService);
    }
}
