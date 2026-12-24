package dfgg.application.dataversion;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 복제가 올리는 서빙 데이터 버전({@code data_version.serving_stats})을 메모리에 들고 있는다.
 *
 * <p>처음 쓸 때 DB에서 읽고, 이후엔 알림이나 관리 API가 준 값으로 올린다. 지금보다 클 때만 올리므로 같은 값을 여러 번 받아도 된다.
 */
public class ServingDataVersion {

    private static final Logger log = LoggerFactory.getLogger(ServingDataVersion.class);
    private static final long NOT_LOADED = -1;

    private final LongSupplier databaseVersion;
    private final AtomicLong current = new AtomicLong(NOT_LOADED);
    private final List<LongConsumer> subscribers = new CopyOnWriteArrayList<>();

    public ServingDataVersion(LongSupplier databaseVersion) {
        this.databaseVersion = databaseVersion;
    }

    public long current() {
        long version = current.get();
        if (version != NOT_LOADED) {
            return version;
        }
        return refresh();
    }

    /** DB 값을 다시 읽어 올린다. 기동, 리스너 재연결, 관리 API에서 부른다. */
    public long refresh() {
        update(databaseVersion.getAsLong());
        return current.get();
    }

    /** 지금보다 클 때만 올리고 구독자에게 알린다. */
    public boolean update(long version) {
        long previous = current.getAndAccumulate(version, Math::max);
        if (version <= previous) {
            return false;
        }
        log.info("서빙 데이터 버전 변경: {} -> {}", previous, version);
        if (previous != NOT_LOADED) {
            subscribers.forEach(subscriber -> subscriber.accept(version));
        }
        return true;
    }

    public void subscribe(LongConsumer subscriber) {
        subscribers.add(subscriber);
    }
}
