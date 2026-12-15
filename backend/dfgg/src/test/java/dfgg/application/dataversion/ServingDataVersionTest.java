package dfgg.application.dataversion;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ServingDataVersionTest {

    @Test
    @DisplayName("처음 쓸 때 한 번만 DB에서 읽는다")
    void current_WhenFirstUsed_ReadsDatabaseOnce() {
        // given
        AtomicInteger reads = new AtomicInteger();
        ServingDataVersion version = new ServingDataVersion(() -> {
            reads.incrementAndGet();
            return 7;
        });

        // when
        long first = version.current();
        long second = version.current();

        // then
        assertThat(first).isEqualTo(7);
        assertThat(second).isEqualTo(7);
        assertThat(reads.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("지금보다 작거나 같은 값은 무시하고 구독자에게 알리지 않는다")
    void update_WhenNotGreater_IgnoresAndDoesNotNotify() {
        // given
        ServingDataVersion version = new ServingDataVersion(() -> 5);
        List<Long> received = new ArrayList<>();
        version.subscribe(received::add);
        version.current();

        // when
        boolean lower = version.update(4);
        boolean same = version.update(5);
        boolean higher = version.update(6);

        // then
        assertThat(lower).isFalse();
        assertThat(same).isFalse();
        assertThat(higher).isTrue();
        assertThat(received).containsExactly(6L);
    }

    @Test
    @DisplayName("처음 읽어 온 값은 변경으로 알리지 않는다")
    void refresh_WhenFirstLoad_DoesNotNotify() {
        // given
        ServingDataVersion version = new ServingDataVersion(() -> 3);
        List<Long> received = new ArrayList<>();
        version.subscribe(received::add);

        // when
        version.refresh();

        // then
        assertThat(received).isEmpty();
        assertThat(version.current()).isEqualTo(3);
    }

    @Test
    @DisplayName("다시 읽어 DB 값이 올랐으면 구독자에게 알린다")
    void refresh_WhenDatabaseVersionRose_Notifies() {
        // given
        AtomicLong database = new AtomicLong(3);
        ServingDataVersion version = new ServingDataVersion(database::get);
        List<Long> received = new ArrayList<>();
        version.subscribe(received::add);
        version.current();
        database.set(4);

        // when
        long refreshed = version.refresh();

        // then
        assertThat(refreshed).isEqualTo(4);
        assertThat(received).containsExactly(4L);
    }
}
