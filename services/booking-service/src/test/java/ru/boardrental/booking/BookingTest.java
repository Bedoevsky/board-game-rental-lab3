package ru.boardrental.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);

    @TempDir Path temp;

    @Test
    void retriesKeepIdAndDetectChangesWithinTheSameUser() {
        UUID key = UUID.randomUUID();
        var request = request();
        var booking = booking(CLOCK);
        UUID id = booking.submit(HttpApi.CLIENT, key, request);
        var restarted = booking(CLOCK);

        assertThat(restarted.submit(HttpApi.CLIENT, key, request)).isEqualTo(id);
        var changed = new Booking.Request(request.gameId(), request.pointId(), request.slotId(),
                request.startsOn(), request.endsOn().plusDays(1));
        assertThatThrownBy(() -> restarted.submit(HttpApi.CLIENT, key, changed))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));
        assertThat(restarted.submit(HttpApi.OTHER_CLIENT, key, request)).isNotEqualTo(id);
        assertThatThrownBy(() -> restarted.status(HttpApi.OTHER_CLIENT, id))
                .isInstanceOfSatisfying(ApiProblem.class, failure -> assertThat(failure.code()).isEqualTo("BOOKING_NOT_FOUND"));
    }

    @Test
    void expiredSagaWithoutStartedReservationsSavesCancellationAndOutboxTogether() throws Exception {
        UUID id = booking(CLOCK).submit(HttpApi.CLIENT, UUID.randomUUID(), request());
        var restarted = booking(Clock.offset(CLOCK, Duration.ofMinutes(2)));
        restarted.work();

        var status = restarted.status(HttpApi.CLIENT, id);
        assertThat(status.status()).isEqualTo(Booking.Status.CANCELLED);
        assertThat(status.failureCode()).isEqualTo("DEPENDENCY_TIMEOUT");
        var state = mapper().readValue(temp.resolve("booking.json").toFile(), Booking.State.class);
        assertThat(state.outbox().values()).singleElement().satisfies(event -> {
            assertThat(event.eventType()).isEqualTo("booking.cancelled");
            assertThat(event.correlationId()).isEqualTo(id);
        });
    }

    private Booking booking(Clock clock) {
        return new Booking(temp.resolve("booking.json"), mapper(), "unit-test", clock);
    }

    private static ObjectMapper mapper() {
        return new ObjectMapper().findAndRegisterModules();
    }

    private static Booking.Request request() {
        return new Booking.Request(UUID.randomUUID(), HttpApi.DEMO_POINT, UUID.randomUUID(),
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 5));
    }
}
