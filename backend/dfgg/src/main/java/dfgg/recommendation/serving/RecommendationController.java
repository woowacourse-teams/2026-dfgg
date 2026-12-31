package dfgg.recommendation.serving;

import dfgg.catalog.language.Language;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationV4Request;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationV5Request;
import dfgg.recommendation.serving.dto.response.NextItemRecommendationV4Response;
import jakarta.validation.Valid;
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

    private final NextItemRecommendationV4Service nextItemRecommendationV4Service;

    public RecommendationController(NextItemRecommendationV4Service nextItemRecommendationV4Service) {
        this.nextItemRecommendationV4Service = nextItemRecommendationV4Service;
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
