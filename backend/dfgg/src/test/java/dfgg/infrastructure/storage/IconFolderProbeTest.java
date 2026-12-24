package dfgg.infrastructure.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dfgg.infrastructure.storage.IconFolderProbe.Presence;
import java.net.InetSocketAddress;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IconFolderProbeTest {

    private HttpServer server;
    private String base;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int status = Integer.parseInt(exchange.getRequestURI().getPath().substring(1));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @ParameterizedTest(name = "{0} 응답이면 {1}")
    @DisplayName("공개 버킷의 응답 코드로 폴더가 있는지 판단한다. 공개 버킷은 없는 객체에 403을 준다")
    @CsvSource({"200, EXISTS", "403, MISSING", "404, MISSING", "500, UNKNOWN"})
    void check_ByStatus(int status, Presence expected) {
        Presence presence = new IconFolderProbe(Duration.ofSeconds(2)).check(base + status);

        assertThat(presence).isEqualTo(expected);
    }

    @Test
    @DisplayName("연결할 수 없으면 알 수 없음으로 본다")
    void check_WhenUnreachable_Unknown() {
        server.stop(0);

        Presence presence = new IconFolderProbe(Duration.ofSeconds(2)).check(base + "200");

        assertThat(presence).isEqualTo(Presence.UNKNOWN);
    }
}
