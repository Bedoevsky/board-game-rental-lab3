package ru.boardrental.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.JsonStore;
import ru.boardrental.common.RentalEvents;
import ru.boardrental.common.ServiceHttp;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

final class Booking {
    private static final Logger log = LoggerFactory.getLogger(Booking.class);
    private static final Duration SAGA_WINDOW = Duration.ofMinutes(2);
    private final JsonStore<State> store;
    private final ServiceHttp http;
    private final RentalEvents.Broker broker;
    private final Clock clock;
    private Instant nextPublish = Instant.EPOCH;

    Booking(Path file, ObjectMapper mapper, String token, Clock clock) {
        this.clock = clock;
        store = new JsonStore<>(file, mapper, State.class,
                () -> new State(new HashMap<>(), new HashMap<>(), new LinkedHashMap<>()));
        http = new ServiceHttp(mapper, token);
        broker = new RentalEvents.Broker(mapper, token);
    }

    UUID submit(UUID owner, UUID key, Request request) {
        Inputs.required(request.gameId(), request.pointId(), request.slotId());
        Inputs.days(request.startsOn(), request.endsOn());

        return store.update(state -> {
            String ownerKey = owner + "/" + key;
            UUID previous = state.keys().get(ownerKey);
            if (previous != null) {
                Inputs.sameOperation(state.jobs().get(previous).request, request);
                return previous;
            }
            var job = new Job();
            job.id = UUID.randomUUID();
            job.owner = owner;
            job.request = request;
            job.createdAt = clock.instant();
            job.status = Status.PENDING;
            job.step = Step.TARIFF;
            job.nextAttempt = job.createdAt;
            state.jobs().put(job.id, job);
            state.keys().put(ownerKey, job.id);
            log.info("Booking {} accepted", job.id);
            return job.id;
        });
    }

    View status(UUID owner, UUID id) {
        return store.read(state -> {
            Job job = state.jobs().get(id);
            if (job == null || !owner.equals(job.owner)) {
                throw new ApiProblem(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND",
                        "Бронь отсутствует или принадлежит другому пользователю.");
            }
            return new View(id, job.request.gameId(), job.request.pointId(), job.request.slotId(),
                    job.request.startsOn(), job.request.endsOn(), job.status, job.createdAt, job.quote, job.failureCode);
        });
    }

    @Scheduled(fixedDelay = 100)
    void work() {
        Instant now = clock.instant();
        var job = store.read(state -> state.jobs().values().stream()
                .filter(row -> row.step != Step.DONE && (!row.nextAttempt.isAfter(now) || expired(row, now)))
                .min(Comparator.comparing(row -> row.nextAttempt)).orElse(null));
        if (job == null) {
            return;
        }
        try {
            if (expired(job, now)) {
                beginCancellation(job.id, "DEPENDENCY_TIMEOUT");
                return;
            }
            switch (job.step) {
                case TARIFF -> captureTariff(job);
                case INVENTORY -> reserveInventory(job);
                case PICKUP -> reservePickup(job);
                case RELEASE_PICKUP -> releasePickup(job);
                case RELEASE_INVENTORY -> releaseInventory(job);
                case DONE -> throw new IllegalStateException("Scheduled a finished booking");
            }
        } catch (BusinessFailure failure) {
            beginCancellation(job.id, failure.code);
        } catch (ServiceHttp.Unavailable failure) {
            retry(job, failure);
        }
    }

    @Scheduled(fixedDelay = 300)
    void publish() {
        if (clock.instant().isBefore(nextPublish)) {
            return;
        }
        var pending = store.read(state -> state.outbox().values().stream().findFirst().orElse(null));
        if (pending == null) {
            return;
        }
        try {
            broker.publish(pending);
            store.update(state -> state.outbox().remove(pending.eventId()));
            log.info("Published {} for booking {}", pending.eventType(), pending.correlationId());
        } catch (ServiceHttp.Unavailable failure) {
            nextPublish = clock.instant().plusSeconds(2);
            log.debug("Broker temporarily unavailable", failure);
        }
    }

    private void captureTariff(Job job) {
        var response = http.call("catalog-service", "/internal/v1/games/" + job.request.gameId() + "/tariff",
                "GET", null, null);
        if (response.statusCode() == 404) {
            throw new BusinessFailure("GAME_UNAVAILABLE");
        }
        expect(response, 200);
        Tariff tariff = http.json(response, Tariff.class);
        long total = Math.multiplyExact(tariff.dailyPriceKopecks(), Inputs.days(job.request.startsOn(), job.request.endsOn()));
        advance(job.id, Step.INVENTORY, saved -> saved.quote =
                new Quote(tariff.tariffVersion(), tariff.dailyPriceKopecks(), tariff.currency(), total));
    }

    private void reserveInventory(Job job) {
        if (!job.inventoryStarted) {
            advance(job.id, Step.INVENTORY, saved -> saved.inventoryStarted = true);
        }
        var request = new InventoryRequest(job.request.gameId(), job.request.pointId(), job.request.startsOn(), job.request.endsOn());
        var response = http.call("inventory-service", "/internal/v1/inventory-reservations/" + job.id,
                "PUT", request, stepKey(job, "reserve-inventory"));
        if (response.statusCode() == 409 && code(response).equals("NO_COPY")) {
            throw new BusinessFailure("GAME_UNAVAILABLE");
        }
        expect(response, 200);
        InventoryReservation reservation = http.json(response, InventoryReservation.class);
        advance(job.id, Step.PICKUP, saved -> saved.copyId = reservation.copyId());
    }

    private void reservePickup(Job job) {
        if (!job.pickupStarted) {
            advance(job.id, Step.PICKUP, saved -> saved.pickupStarted = true);
        }
        var request = new PickupRequest(job.request.pointId(), job.request.slotId(), job.request.startsOn());
        var response = http.call("pickup-service", "/internal/v1/pickup-reservations/" + job.id,
                "PUT", request, stepKey(job, "reserve-pickup"));
        if (response.statusCode() == 404) {
            throw new BusinessFailure("SLOT_UNAVAILABLE");
        }
        if (response.statusCode() == 409) {
            String code = code(response);
            switch (code) {
                case "SLOT_FULL", "SLOT_EXPIRED", "SLOT_MISMATCH" -> throw new BusinessFailure(code);
                default -> throw new ServiceHttp.Unavailable("Pickup conflict: " + code);
            }
        }
        expect(response, 200);
        PickupReservation slot = http.json(response, PickupReservation.class);
        store.update(state -> {
            var saved = state.jobs().get(job.id);
            if (expired(saved, clock.instant())) {
                startCompensation(state, saved, "DEPENDENCY_TIMEOUT");
                return null;
            }
            var event = new RentalEvents.Confirmed(job.id, job.owner, job.request.gameId(), job.request.pointId(),
                    job.request.slotId(), job.copyId, job.request.startsOn(), job.request.endsOn(), slot.startsAt(),
                    slot.endsAt(), job.quote.totalPriceKopecks(), job.quote.currency());
            finish(state, saved, Status.CONFIRMED, RentalEvents.CONFIRMED, event);
            return null;
        });
    }

    private void releasePickup(Job job) {
        var response = http.call("pickup-service", "/internal/v1/pickup-reservations/" + job.id,
                "DELETE", null, stepKey(job, "release-pickup"));
        expect(response, 204);
        if (job.inventoryStarted) {
            advance(job.id, Step.RELEASE_INVENTORY, saved -> saved.pickupStarted = false);
        } else {
            completeCancellation(job.id);
        }
    }

    private void releaseInventory(Job job) {
        var response = http.call("inventory-service", "/internal/v1/inventory-reservations/" + job.id,
                "DELETE", null, stepKey(job, "release-inventory"));
        expect(response, 204);
        completeCancellation(job.id);
    }

    private void beginCancellation(UUID id, String code) {
        store.update(state -> {
            startCompensation(state, state.jobs().get(id), code);
            return null;
        });
    }

    private void startCompensation(State state, Job saved, String code) {
        saved.status = Status.CANCELLING;
        saved.failureCode = code;
        saved.compensationStartedAt = clock.instant();
        schedule(saved, clock.instant());
        if (saved.pickupStarted) {
            saved.step = Step.RELEASE_PICKUP;
        } else if (saved.inventoryStarted) {
            saved.step = Step.RELEASE_INVENTORY;
        } else {
            cancel(state, saved);
        }
        log.info("Booking {} failed with {}", saved.id, code);
    }

    private void completeCancellation(UUID id) {
        store.update(state -> {
            cancel(state, state.jobs().get(id));
            return null;
        });
    }

    private void cancel(State state, Job saved) {
        var event = new RentalEvents.Cancelled(saved.id, saved.owner, saved.failureCode);
        finish(state, saved, Status.CANCELLED, RentalEvents.CANCELLED, event);
    }

    private void finish(State state, Job job, Status status, String type, Object payload) {
        job.status = status;
        job.step = Step.DONE;
        var event = broker.event(type, job.id, clock.instant(), payload);
        state.outbox().put(event.eventId(), event);
        log.info("Booking {} reached {}", job.id, status);
    }

    private void advance(UUID id, Step nextStep, Consumer<Job> change) {
        store.update(state -> {
            Job saved = state.jobs().get(id);
            change.accept(saved);
            saved.step = nextStep;
            schedule(saved, clock.instant());
            return null;
        });
    }

    private static void schedule(Job saved, Instant when) {
        saved.failures = 0;
        saved.nextAttempt = when;
    }

    private void retry(Job failed, ServiceHttp.Unavailable failure) {
        store.update(state -> {
            Job saved = state.jobs().get(failed.id);
            Instant now = clock.instant();
            long seconds = Math.min(15, 1L << Math.min(saved.failures, 4));
            saved.failures++;
            saved.nextAttempt = now.plusSeconds(seconds);
            if (saved.compensationStartedAt != null && !saved.compensationAlerted
                    && !now.isBefore(saved.compensationStartedAt.plus(Duration.ofMinutes(5)))) {
                saved.compensationAlerted = true;
                log.error("Compensation for {} has been pending for at least 5 minutes", saved.id);
            }
            log.warn("Retrying {} for booking {} in {} s ({})", failed.step, failed.id, seconds, failure.getMessage());
            return null;
        });
    }

    private static boolean expired(Job job, Instant now) {
        return job.status == Status.PENDING && !now.isBefore(job.createdAt.plus(SAGA_WINDOW));
    }

    private String code(HttpResponse<byte[]> response) {
        return http.json(response, HttpApi.ProblemBody.class).code();
    }

    private static void expect(HttpResponse<byte[]> response, int status) {
        if (response.statusCode() != status) {
            throw new ServiceHttp.Unavailable("Expected HTTP " + status + ", received " + response.statusCode());
        }
    }

    private static String stepKey(Job job, String action) {
        return UUID.nameUUIDFromBytes((job.id + "/" + action).getBytes(StandardCharsets.UTF_8)).toString();
    }

    enum Status { PENDING, CONFIRMED, CANCELLING, CANCELLED }
    enum Step { TARIFF, INVENTORY, PICKUP, RELEASE_PICKUP, RELEASE_INVENTORY, DONE }

    record Request(UUID gameId, UUID pointId, UUID slotId, LocalDate startsOn, LocalDate endsOn) {}
    record Quote(int tariffVersion, long dailyPriceKopecks, String currency, long totalPriceKopecks) {}
    record View(UUID bookingId, UUID gameId, UUID pointId, UUID slotId, LocalDate startsOn, LocalDate endsOn,
                Status status, Instant createdAt, Quote quote, String failureCode) {}
    record Tariff(UUID gameId, int tariffVersion, long dailyPriceKopecks, String currency) {}
    record InventoryRequest(UUID gameId, UUID pointId, LocalDate startsOn, LocalDate endsOn) {}
    record InventoryReservation(UUID bookingId, UUID copyId, UUID gameId, UUID pointId, LocalDate startsOn,
                                LocalDate endsOn) {}
    record PickupRequest(UUID pointId, UUID slotId, LocalDate pickupDate) {}
    record PickupReservation(UUID bookingId, UUID pointId, UUID slotId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    record State(Map<String, UUID> keys, Map<UUID, Job> jobs, Map<UUID, RentalEvents.Event> outbox) {}

    static final class Job {
        public UUID id;
        public UUID owner;
        public Request request;
        public Instant createdAt;
        public Status status;
        public Step step;
        public Instant nextAttempt;
        public String failureCode;
        public boolean inventoryStarted;
        public boolean pickupStarted;
        public boolean compensationAlerted;
        public Instant compensationStartedAt;
        public int failures;
        public UUID copyId;
        public Quote quote;
    }

    private static final class BusinessFailure extends RuntimeException {
        private final String code;

        BusinessFailure(String code) {
            this.code = code;
        }
    }
}
