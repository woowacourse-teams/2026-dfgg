package dfgg.matchdata.normalization;

import dfgg.matchdata.normalization.purchase.PurchaseNormalizationBatchResult;
import dfgg.matchdata.normalization.purchase.PurchaseNormalizationResult;
import dfgg.matchdata.normalization.purchase.StoredParticipantItemPurchaseNormalizationService;
import dfgg.matchdata.normalization.rune.ParticipantRuneNormalizationBatchService;
import dfgg.matchdata.normalization.rune.RuneNormalizationBatchResult;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin")
public class MatchNormalizationController {

    private final StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService;
    private final ParticipantRuneNormalizationBatchService runeNormalizationService;
    private final MatchRenormalizationService renormalizationService;

    public MatchNormalizationController(
            StoredParticipantItemPurchaseNormalizationService purchaseNormalizationService,
            ParticipantRuneNormalizationBatchService runeNormalizationService,
            MatchRenormalizationService renormalizationService
    ) {
        this.purchaseNormalizationService = purchaseNormalizationService;
        this.runeNormalizationService = runeNormalizationService;
        this.renormalizationService = renormalizationService;
    }

    /**
     * 저장된 Raw Match와 Timeline을 읽어 모든 경기의 구매를 즉시 정규화한다.
     * 각 경기의 패치와 카탈로그 빌드는 원천 데이터에서 결정한다.
     */
    @PostMapping("/riot/matches/purchases/normalize")
    public ResponseEntity<PurchaseNormalizationResult> normalizePurchases() {
        return ResponseEntity.ok(purchaseNormalizationService.normalizeAll());
    }

    /**
     * 지정한 패치의 구매만 커서 기반 배치로 정규화한다.
     * 전체 정규화는 끊기면 처음부터 다시 돌아야 하므로, 학습에 필요한 패치만 이어서 돌릴 때 쓴다.
     * 응답의 {@code nextCursor}를 {@code afterMatchId}로 넘겨 {@code hasMore}가 false가 될 때까지 반복한다.
     */
    @PostMapping("/riot/matches/purchases/normalize/patch")
    public ResponseEntity<PurchaseNormalizationBatchResult> normalizePurchasesForPatch(
            @RequestParam @Pattern(regexp = "[0-9]+\\.[0-9]+") String patch,
            @RequestParam(defaultValue = "") String afterMatchId,
            @RequestParam @Min(1) @Max(1000) int limit
    ) {
        return ResponseEntity.ok(purchaseNormalizationService.normalizePatch(patch, afterMatchId, limit));
    }

    /**
     * 지정한 패치의 참가자 룬을 저장된 Raw Match에서 커서 기반 배치로 채운다.
     * 응답의 {@code nextCursor}를 {@code afterMatchId}로 넘겨 {@code hasMore}가 false가 될 때까지 반복한다.
     */
    @PostMapping("/riot/matches/runes/normalize/patch")
    public ResponseEntity<RuneNormalizationBatchResult> normalizeRunesForPatch(
            @RequestParam @Pattern(regexp = "[0-9]+\\.[0-9]+") String patch,
            @RequestParam(defaultValue = "") String afterMatchId,
            @RequestParam @Min(1) @Max(1000) int limit
    ) {
        return ResponseEntity.ok(runeNormalizationService.normalizePatch(patch, afterMatchId, limit));
    }

    /**
     * 이미 정규화된 매치를 원본에서 다시 정규화한다.
     * 정규화 로직을 고쳤을 때 기존 데이터에 반영하는 유일한 경로다.
     * {@code /riot/matches/normalize}는 아직 정규화되지 않은 매치만 처리한다.
     * <p>
     * Riot API를 호출하지 않는다(티어 표본 경로 사용).
     * 단일 API 키의 rate limit과 무관하다.
     * <p>
     * {@code limit}은 필수다. 기본값을 두면 실수로 전량을 한 번에 돌리게 되는데, 운영 DB에
     * 그건 되돌리기 어려운 작업이다. 응답의 {@code nextCursor}를 {@code afterMatchId}로 넘겨
     * 이어서 돌린다.
     */
    @PostMapping("/riot/matches/renormalize")
    public ResponseEntity<RenormalizationResult> renormalize(
            @RequestParam
            @Pattern(regexp = "IRON|BRONZE|SILVER|GOLD|PLATINUM|EMERALD|DIAMOND|MASTER|GRANDMASTER|CHALLENGER")
            String tier,
            @RequestParam(defaultValue = "") String afterMatchId,
            @RequestParam @Min(1) @Max(1000) int limit
    ) {
        return ResponseEntity.ok(renormalizationService.renormalize(tier, afterMatchId, limit));
    }
}
