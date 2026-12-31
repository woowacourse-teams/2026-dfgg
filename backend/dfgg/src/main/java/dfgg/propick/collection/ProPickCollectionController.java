package dfgg.propick.collection;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/mining")
public class ProPickCollectionController {

    private final ProPickCollectionService proPickCollectionService;

    public ProPickCollectionController(ProPickCollectionService proPickCollectionService) {
        this.proPickCollectionService = proPickCollectionService;
    }

    /** 주요 리그의 최근 대회 픽을 Leaguepedia에서 받아 저장한다. 요청 사이 12초라 수 분 걸린다. 멱등하다. */
    @PostMapping("/pro-picks")
    public ResponseEntity<ProPickCollectionResult> collectProPicks() {
        return ResponseEntity.ok(proPickCollectionService.collect());
    }
}
