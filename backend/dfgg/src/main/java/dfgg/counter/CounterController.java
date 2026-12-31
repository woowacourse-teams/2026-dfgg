package dfgg.counter;

import dfgg.catalog.language.Language;
import dfgg.counter.dto.CounterRequest;
import dfgg.counter.dto.CounterResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/counters")
public class CounterController {

    private final CounterService counterService;

    public CounterController(CounterService counterService) {
        this.counterService = counterService;
    }

    @PostMapping
    public ResponseEntity<CounterResponse> recommend(
            @Valid @RequestBody CounterRequest request,
            @RequestHeader(value = HttpHeaders.ACCEPT_LANGUAGE, required = false) String acceptLanguage
    ) {
        CounterResponse response = counterService.recommend(request, Language.fromAcceptLanguage(acceptLanguage));
        return ResponseEntity.ok(response);
    }
}
