package dfgg.infrastructure.dataversion;

import dfgg.application.dataversion.ServingDataVersion;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * {@code LISTEN data_version}으로 복제 알림을 받아 서빙 데이터 버전을 올린다.
 *
 * <p>커넥션 풀 밖의 전용 연결을 쓴다. LISTEN 뒤에 DB 값을 읽어서, 끊긴 사이 놓친 알림을 다시 붙을 때 따라잡는다.
 */
public class DataVersionListener implements SmartLifecycle {

    static final String CHANNEL = "data_version";
    private static final Logger log = LoggerFactory.getLogger(DataVersionListener.class);

    private final ConnectionFactory connectionFactory;
    private final ServingDataVersion servingDataVersion;
    private final Duration waitTimeout;
    private final Duration retryDelay;

    private volatile boolean running;
    private volatile Connection connection;
    private Thread thread;

    public DataVersionListener(
            ConnectionFactory connectionFactory,
            ServingDataVersion servingDataVersion,
            Duration waitTimeout,
            Duration retryDelay
    ) {
        this.connectionFactory = connectionFactory;
        this.servingDataVersion = servingDataVersion;
        this.waitTimeout = waitTimeout;
        this.retryDelay = retryDelay;
    }

    @Override
    public synchronized void start() {
        running = true;
        thread = Thread.ofPlatform().daemon().name("data-version-listener").start(this::loop);
    }

    @Override
    public synchronized void stop() {
        running = false;
        closeQuietly();
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        while (running) {
            try {
                listen();
            } catch (SQLException | RuntimeException exception) {
                if (running) {
                    log.warn("data_version 리스너 연결이 끊겼다, {}초 뒤 다시 연결한다", retryDelay.toSeconds(), exception);
                }
            } finally {
                closeQuietly();
            }
            sleepBeforeRetry();
        }
    }

    private void listen() throws SQLException {
        connection = connectionFactory.open();
        try (Statement statement = connection.createStatement()) {
            statement.execute("LISTEN " + CHANNEL);
        }
        servingDataVersion.refresh();
        log.info("data_version 리스너 연결: version={}", servingDataVersion.current());
        PGConnection pgConnection = connection.unwrap(PGConnection.class);
        while (running) {
            PGNotification[] notifications = pgConnection.getNotifications((int) waitTimeout.toMillis());
            if (notifications == null || notifications.length == 0) {
                ping();
                continue;
            }
            for (PGNotification notification : notifications) {
                apply(notification.getParameter());
            }
        }
    }

    /** 알림이 없던 동안 연결이 조용히 죽지 않았는지 본다. 데이터는 읽지 않는다. */
    private void ping() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
        }
    }

    private void apply(String payload) {
        try {
            servingDataVersion.update(Long.parseLong(payload.trim()));
        } catch (NumberFormatException exception) {
            log.warn("data_version 알림 값이 숫자가 아니다, DB에서 다시 읽는다: payload={}", payload);
            servingDataVersion.refresh();
        }
    }

    private void sleepBeforeRetry() {
        if (!running) {
            return;
        }
        try {
            Thread.sleep(retryDelay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void closeQuietly() {
        Connection current = connection;
        connection = null;
        if (current == null) {
            return;
        }
        try {
            current.close();
        } catch (SQLException exception) {
            log.debug("data_version 리스너 연결 닫기 실패", exception);
        }
    }

    @FunctionalInterface
    public interface ConnectionFactory {

        Connection open() throws SQLException;
    }
}
