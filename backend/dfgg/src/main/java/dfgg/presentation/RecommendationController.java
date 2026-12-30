package dfgg.presentation;

import dfgg.application.recommend.MultiBuildRecommendationService;
import dfgg.application.recommend.NextItemRecommendationService;
import dfgg.application.recommend.NextItemRecommendationV4Service;
import dfgg.application.recommend.RecommendationService;
import dfgg.catalog.language.Language;
import dfgg.presentation.dto.request.NextItemRecommendationRequest;
import dfgg.presentation.dto.request.NextItemRecommendationV4Request;
import dfgg.presentation.dto.request.NextItemRecommendationV5Request;
import dfgg.presentation.dto.request.RecommendationRequest;
import dfgg.presentation.dto.response.MultiBuildRecommendationResponse;
import dfgg.presentation.dto.response.NextItemRecommendationResponse;
import dfgg.presentation.dto.response.NextItemRecommendationV4Response;
import dfgg.presentation.dto.response.RecommendationResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/recommendations")
public class RecommendationController {

    private static final Logger log = LoggerFactory.getLogger(RecommendationController.class);

    private final RecommendationService recommendationService;
    private final MultiBuildRecommendationService multiBuildRecommendationService;
    private final NextItemRecommendationService nextItemRecommendationService;
    private final NextItemRecommendationV4Service nextItemRecommendationV4Service;

    public RecommendationController(
            RecommendationService recommendationService,
            MultiBuildRecommendationService multiBuildRecommendationService,
            NextItemRecommendationService nextItemRecommendationService,
            NextItemRecommendationV4Service nextItemRecommendationV4Service
    ) {
        this.recommendationService = recommendationService;
        this.multiBuildRecommendationService = multiBuildRecommendationService;
        this.nextItemRecommendationService = nextItemRecommendationService;
        this.nextItemRecommendationV4Service = nextItemRecommendationV4Service;
    }

    @PostMapping("/v1")
    public ResponseEntity<RecommendationResponse> recommendV1(
            @Valid @RequestBody RecommendationRequest request
    ) {
        RecommendationResponse response = recommendationService.recommend(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/v2")
    public ResponseEntity<MultiBuildRecommendationResponse> recommendV2(
            @Valid @RequestBody RecommendationRequest request
    ) {
        MultiBuildRecommendationResponse response =
                multiBuildRecommendationService.recommend(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/v3")
    public ResponseEntity<NextItemRecommendationResponse> recommendV3(
            @Valid @RequestBody NextItemRecommendationRequest request,
            @RequestHeader(value = HttpHeaders.ACCEPT_LANGUAGE, required = false) String acceptLanguage
    ) {
        NextItemRecommendationResponse response = nextItemRecommendationService.recommendNextItem(
                request, Language.fromAcceptLanguage(acceptLanguage));

        // temp log
        log.info("v3 recommendation champion={} position={} purchased={} recommended={}",
                request.myChampion().name(),
                request.myChampion().position(),
                request.purchasedItemIds(),
                response.recommendedItems().stream().map(item -> item.id() + ":" + item.name()).toList());

        return ResponseEntity.ok(response);
    }

    @PostMapping("/v4")
    public ResponseEntity<NextItemRecommendationV4Response> recommendV4(
            @Valid @RequestBody NextItemRecommendationV4Request request,
            @RequestHeader(value = HttpHeaders.ACCEPT_LANGUAGE, required = false) String acceptLanguage
    ) {
        NextItemRecommendationV4Response response = nextItemRecommendationV4Service.recommendNextItem(
                request, Language.fromAcceptLanguage(acceptLanguage));
        return ResponseEntity.ok(response);
    }

    /**
     * v4와 같은 추천에 10명의 지금 상태를 더 받는다. Core 순위에 게임 상황이 반영된다.
     * 응답은 v4와 같은 모양이다. 서버에 게임 상황 모델이 없으면 지금 모델로 순위를 매긴다.
     */
    @PostMapping("/v5")
    public ResponseEntity<NextItemRecommendationV4Response> recommendV5(
            @Valid @RequestBody NextItemRecommendationV5Request request,
            @RequestHeader(value = HttpHeaders.ACCEPT_LANGUAGE, required = false) String acceptLanguage
    ) {
        NextItemRecommendationV4Response response = nextItemRecommendationV4Service.recommendNextItem(
                request.toV4Request(), request.toGameState(), Language.fromAcceptLanguage(acceptLanguage));
        return ResponseEntity.ok(response);
    }
}
