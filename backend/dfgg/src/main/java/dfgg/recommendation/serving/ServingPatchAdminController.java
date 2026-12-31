package dfgg.recommendation.serving;

import dfgg.catalog.patch.PatchVersion;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.serving.dto.ServingPatchStatusResponse;
import java.util.Comparator;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 복제 뒤 확인 단계(confirm-serving-patch.sh)가 이 서버의 패치 캐시가 새 패치로 바뀌었는지 보고, 갱신을 요청한다. */
@RestController
@RequestMapping("/admin/serving-patch")
public class ServingPatchAdminController {

    private final RecentPatchWindowCache window;
    private final ServingPatchRefresher refresher;

    public ServingPatchAdminController(RecentPatchWindowCache window, ServingPatchRefresher refresher) {
        this.window = window;
        this.refresher = refresher;
    }

    @GetMapping
    public ResponseEntity<ServingPatchStatusResponse> status() {
        return ResponseEntity.ok(currentStatus());
    }

    @PostMapping("/refresh")
    public ResponseEntity<ServingPatchStatusResponse> refresh() {
        refresher.requestRefresh();
        return ResponseEntity.ok(currentStatus());
    }

    private ServingPatchStatusResponse currentStatus() {
        return new ServingPatchStatusResponse(window.current().patches().stream()
                .map(PatchVersion::of)
                .sorted(Comparator.reverseOrder())
                .map(PatchVersion::value)
                .collect(Collectors.joining(",")));
    }
}
