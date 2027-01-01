package dfgg.recommendation.serving.component;

import dfgg.catalog.datadragon.DataDragonClient;
import dfgg.catalog.datadragon.ItemResponse;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Component 추천이 쓸 패치의 아이템 카탈로그를 Data Dragon에서 받는다. */
public class ComponentCatalogLoader {

    private final RestClient.Builder restClients;

    public ComponentCatalogLoader(RestClient.Builder restClients) {
        this.restClients = restClients;
    }

    public ItemResponse load(String patch) {
        DataDragonClient client = client();
        return client.getLocalizedItems(client.resolveItemDataVersionForPatch(patch));
    }

    private DataDragonClient client() {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var requests = new JdkClientHttpRequestFactory(httpClient);
        requests.setReadTimeout(Duration.ofSeconds(5));
        return new DataDragonClient(restClients.clone().requestFactory(requests));
    }
}
