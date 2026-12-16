package dfgg.infrastructure.storage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** 아이콘 공개 URL에 HEAD를 보내 그 패치 폴더가 S3에 있는지 본다. 공개 버킷은 없는 객체에 403을 준다. */
public class IconFolderProbe {

    public enum Presence { EXISTS, MISSING, UNKNOWN }

    private final HttpClient client;
    private final Duration timeout;

    public IconFolderProbe(Duration timeout) {
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.timeout = timeout;
    }

    public Presence check(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .timeout(timeout)
                .build();
        try {
            return presenceOf(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        } catch (IOException exception) {
            return Presence.UNKNOWN;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Presence.UNKNOWN;
        }
    }

    private Presence presenceOf(int status) {
        if (status == 200) {
            return Presence.EXISTS;
        }
        if (status == 403 || status == 404) {
            return Presence.MISSING;
        }
        return Presence.UNKNOWN;
    }
}
