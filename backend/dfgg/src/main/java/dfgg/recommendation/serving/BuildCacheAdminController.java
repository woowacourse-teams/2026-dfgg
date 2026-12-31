package dfgg.recommendation.serving;

import dfgg.recommendation.candidate.generator.transition.BuildTransitionReader;
import dfgg.recommendation.candidate.generator.transition.CachingBuildTransitionReader;
import dfgg.recommendation.serving.dto.BuildCacheStatusResponse;
import dfgg.stats.version.ServingDataVersion;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 복제 뒤 확인 단계(load-target.sh)가 이 서버의 Build 캐시가 새 복제 버전으로 바뀌었는지 보고, 뒤처졌으면 갱신을 요청한다.
 */
@RestController
@RequestMapping("/admin/build-cache")
@ConditionalOnExpression("${recommendation.build-cache.enabled:true}")
public class BuildCacheAdminController {

    private final CachingBuildTransitionReader reader;
    private final ServingDataVersion servingDataVersion;

    public BuildCacheAdminController(BuildTransitionReader reader, ServingDataVersion servingDataVersion) {
        this.reader = (CachingBuildTransitionReader) reader;
        this.servingDataVersion = servingDataVersion;
    }

    @GetMapping
    public ResponseEntity<BuildCacheStatusResponse> status() {
        return ResponseEntity.ok(BuildCacheStatusResponse.of(reader, servingDataVersion.current()));
    }

    /**
     * DB의 복제 버전을 다시 읽고 세대 갱신을 요청한다. 버전이 그대로여도 Core 목록, 패치 창이 바뀌었으면 새 세대로 바꾼다.
     * 워밍업은 백그라운드에서 돌고 바로 돌아온다.
     */
    @PostMapping("/refresh")
    public ResponseEntity<BuildCacheStatusResponse> refresh() {
        long known = servingDataVersion.refresh();
        reader.requestRefresh();
        return ResponseEntity.ok(BuildCacheStatusResponse.of(reader, known));
    }
}
