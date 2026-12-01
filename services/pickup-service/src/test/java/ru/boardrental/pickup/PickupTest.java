package ru.boardrental.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PickupTest {
    @TempDir Path temp;

    @Test
    void capacityIsRestoredOnceAndLateRetriesCannotConsumeIt() {
        var clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), Inputs.MOSCOW);
        var pickup = new Pickup(temp.resolve("pickup.json"), new ObjectMapper().findAndRegisterModules(), "unit-test", clock);
        var date = LocalDate.now(clock);
        UUID point = HttpApi.DEMO_POINT;
        UUID slot = pickup.slots(point, date, 0, 20).items().get(0).slotId();
        var request = new Pickup.Request(point, slot, date);
        UUID booking = UUID.randomUUID();
        String reserve = key();
        String release = key();

        var original = pickup.reserve(booking, reserve, request);
        assertThat(pickup.reserve(booking, reserve, request)).isEqualTo(original);
        assertThatThrownBy(() -> pickup.reserve(UUID.randomUUID(), key(), request))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("SLOT_FULL"));
        pickup.release(booking, release);
        pickup.release(booking, release);
        assertThat(pickup.slots(point, date, 0, 20).items().get(0).remaining()).isEqualTo(1);
        assertThatThrownBy(() -> pickup.reserve(booking, reserve, request))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("RESERVATION_CLOSED"));
        assertThat(pickup.reserve(UUID.randomUUID(), key(), request).slotId()).isEqualTo(slot);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
