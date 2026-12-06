package ru.boardrental.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryTest {
    @TempDir Path temp;

    @Test
    void reservationsAllowAdjacentDatesAndRejectOverlaps() {
        var inventory = inventory();
        var original = rental(1, 3);
        UUID id = UUID.randomUUID();
        String key = key();

        var reservation = inventory.reserve(id, key, original);
        assertThat(inventory.reserve(id, key, original)).isEqualTo(reservation);
        assertThat(inventory.available(rental(2, 4))).isFalse();
        assertThat(inventory.available(rental(3, 5))).isFalse();
        assertThatThrownBy(() -> inventory.reserve(UUID.randomUUID(), key(), rental(2, 4)))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("NO_COPY"));
    }

    @Test
    void releasePersistsTombstoneEvenBeforePut() {
        UUID id = UUID.randomUUID();
        var inventory = inventory();
        String release = key();
        inventory.release(id, release);
        inventory.release(id, release);

        var restarted = inventory();
        assertThat(restarted.available(rental(1, 3))).isTrue();
        assertThatThrownBy(() -> restarted.reserve(id, key(), rental(1, 3)))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("RESERVATION_CLOSED"));
        assertThatThrownBy(() -> restarted.release(UUID.randomUUID(), release))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void simultaneousRequestsCannotReserveTheSameCopy() throws Exception {
        var inventory = inventory();
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> tryReserve(inventory, start));
            var second = pool.submit(() -> tryReserve(inventory, start));
            start.countDown();
            assertThat(new String[]{first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder("RESERVED", "NO_COPY");
        } finally {
            pool.shutdownNow();
        }
    }

    private Inventory inventory() {
        return new Inventory(temp.resolve("inventory.json"), new ObjectMapper().findAndRegisterModules());
    }

    private static String tryReserve(Inventory inventory, CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            inventory.reserve(UUID.randomUUID(), key(), rental(1, 3));
            return "RESERVED";
        } catch (ApiProblem failure) {
            return failure.code();
        }
    }

    private static Inventory.Request rental(int starts, int ends) {
        return new Inventory.Request(UUID.fromString("e9dc293a-c426-44bb-99fb-97b57a406138"), HttpApi.DEMO_POINT,
                LocalDate.of(2026, 12, starts), LocalDate.of(2026, 12, ends));
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
