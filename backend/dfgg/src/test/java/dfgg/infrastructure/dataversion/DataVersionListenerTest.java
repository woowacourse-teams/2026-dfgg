package dfgg.infrastructure.dataversion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dfgg.application.dataversion.ServingDataVersion;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DataVersionListenerTest {

    private static final String URL = System.getenv().getOrDefault(
            "TEST_DB_URL", "jdbc:postgresql://127.0.0.1:5432/dfgg_test");
    private static final String USER = System.getenv().getOrDefault("TEST_DB_USERNAME", "dfgg");
    private static final String PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "dfgg");

    private DataVersionListener listener;

    @AfterEach
    void tearDown() {
        if (listener != null) {
            listener.stop();
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, USER, PASSWORD);
    }

    private static void notifyVersion(String payload) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("SELECT pg_notify('data_version', '" + payload + "')");
        }
    }

    @Test
    @DisplayName("NOTIFY로 받은 버전으로 올린다")
    void listen_WhenNotified_UpdatesVersion() throws SQLException {
        // given
        AtomicLong database = new AtomicLong(1);
        ServingDataVersion version = new ServingDataVersion(database::get);
        listener = new DataVersionListener(DataVersionListenerTest::connect, version,
                Duration.ofMillis(200), Duration.ofMillis(100));
        listener.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> version.current() == 1);

        // when
        notifyVersion("9");

        // then
        await().atMost(Duration.ofSeconds(5)).until(() -> version.current() == 9);
    }

    @Test
    @DisplayName("알림 값이 숫자가 아니면 DB에서 다시 읽는다")
    void listen_WhenPayloadInvalid_RefreshesFromDatabase() throws SQLException {
        // given
        AtomicLong database = new AtomicLong(1);
        ServingDataVersion version = new ServingDataVersion(database::get);
        listener = new DataVersionListener(DataVersionListenerTest::connect, version,
                Duration.ofMillis(200), Duration.ofMillis(100));
        listener.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> version.current() == 1);
        database.set(4);

        // when
        notifyVersion("broken");

        // then
        await().atMost(Duration.ofSeconds(5)).until(() -> version.current() == 4);
    }

    @Test
    @DisplayName("연결이 끊기면 다시 붙고, 붙을 때 DB 값을 읽어 끊긴 사이의 변경을 따라잡는다")
    void listen_WhenConnectionDrops_ReconnectsAndCatchesUp() throws SQLException {
        // given
        AtomicLong database = new AtomicLong(1);
        AtomicInteger opened = new AtomicInteger();
        AtomicLong firstPid = new AtomicLong();
        ServingDataVersion version = new ServingDataVersion(database::get);
        listener = new DataVersionListener(() -> {
            Connection connection = connect();
            if (opened.incrementAndGet() == 1) {
                firstPid.set(connection.unwrap(org.postgresql.PGConnection.class).getBackendPID());
            }
            return connection;
        }, version, Duration.ofMillis(200), Duration.ofMillis(100));
        listener.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> version.current() == 1);

        // when: 리스너 연결을 서버 쪽에서 끊고, 그 사이 버전이 오른다(알림은 놓친다)
        database.set(3);
        try (Connection admin = connect(); Statement statement = admin.createStatement()) {
            statement.execute("SELECT pg_terminate_backend(" + firstPid.get() + ")");
        }

        // then
        await().atMost(Duration.ofSeconds(5)).until(() -> opened.get() >= 2 && version.current() == 3);
        assertThat(listener.isRunning()).isTrue();
    }
}
