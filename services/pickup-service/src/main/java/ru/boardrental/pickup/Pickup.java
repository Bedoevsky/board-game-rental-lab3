package ru.boardrental.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.JsonStore;
import ru.boardrental.common.RentalEvents;
import ru.boardrental.common.Subscription;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class Pickup {
    private static final Point DEMO_POINT = new Point(HttpApi.DEMO_POINT, "Пункт на Арбате", "Москва, Арбат, 12");

    private final JsonStore<State> store;
    private final RentalEvents.Broker broker;
    private final Subscription subscription;
    private final Clock clock;

    Pickup(Path file, ObjectMapper mapper, String token, Clock clock) {
        this.clock = clock;
        store = new JsonStore<>(file, mapper, State.class, () -> seed(LocalDate.now(clock)));
        broker = new RentalEvents.Broker(mapper, token);
        subscription = new Subscription(broker, RentalEvents.TOPIC + ".pickup.dlt");
    }

    Inputs.Page<Point> points(int page, int size) {
        return store.read(state -> Inputs.page(state.points(), page, size));
    }

    Inputs.Page<SlotView> slots(UUID point, LocalDate date, int page, int size) {
        return store.read(state -> Inputs.page(state.slots().values().stream()
                .filter(slot -> slot.pointId().equals(point) && slot.date().equals(date) && hasTime(slot))
                .sorted(Comparator.comparing(Slot::startsAt).thenComparing(Slot::slotId))
                .map(slot -> new SlotView(slot.pointId(), slot.slotId(), slot.startsAt(), slot.endsAt(),
                        remaining(state, slot)))
                .toList(), page, size));
    }

    Inputs.Page<Roster> roster(UUID point, LocalDate date, int page, int size) {
        return store.read(state -> Inputs.page(state.roster().values().stream()
                .filter(entry -> entry.pointId().equals(point)
                        && entry.startsAt().atZoneSameInstant(Inputs.MOSCOW).toLocalDate().equals(date))
                .sorted(Comparator.comparing(RentalEvents.Confirmed::startsAt).thenComparing(RentalEvents.Confirmed::bookingId))
                .map(entry -> new Roster(entry.bookingId(), entry.gameId(), entry.copyId(), entry.slotId(),
                        entry.startsAt(), entry.endsAt())).toList(), page, size));
    }

    Reservation reserve(UUID booking, String key, Request request) {
        Inputs.key(key);
        Inputs.required(request.pointId(), request.slotId(), request.pickupDate());
        return store.update(state -> {
            if (state.closed().contains(booking)) {
                throw ApiProblem.conflict("RESERVATION_CLOSED", "Шаг резерва уже закрыт.");
            }
            var operation = new Operation(booking, request);
            Inputs.sameOperation(state.keys().get(key), operation);
            Reservation previous = state.reservations().get(booking);
            if (previous != null) {
                Inputs.sameOperation(state.keys().get(previous.key()), operation);
                Inputs.sameOperation(previous.key(), key);
                return previous;
            }
            Slot slot = state.slots().get(request.slotId());
            if (slot == null) {
                throw new ApiProblem(HttpStatus.NOT_FOUND, "SLOT_NOT_FOUND", "Интервал выдачи не найден.");
            }
            if (!slot.pointId().equals(request.pointId()) || !slot.date().equals(request.pickupDate())) {
                throw ApiProblem.conflict("SLOT_MISMATCH", "Интервал относится к другому пункту или дате.");
            }
            if (!hasTime(slot)) {
                throw ApiProblem.conflict("SLOT_EXPIRED", "До начала интервала меньше двух минут.");
            }
            if (remaining(state, slot) == 0) {
                throw ApiProblem.conflict("SLOT_FULL", "В интервале больше нет свободных мест.");
            }
            var reservation = new Reservation(booking, slot.pointId(), slot.slotId(), slot.startsAt(), slot.endsAt(), key);
            state.reservations().put(booking, reservation);
            state.keys().put(key, operation);
            return reservation;
        });
    }

    void release(UUID booking, String key) {
        Inputs.key(key);
        store.update(state -> {
            var operation = new Operation(booking, null);
            Inputs.sameOperation(state.keys().get(key), operation);
            state.reservations().remove(booking);
            state.closed().add(booking);
            state.keys().put(key, operation);
            return null;
        });
    }

    @Scheduled(fixedDelay = 350)
    void consumeEvents() {
        subscription.poll(() -> store.read(state -> state.inbox().offset), message -> store.update(state -> {
            state.inbox().consume(message, () -> {
                if (RentalEvents.CONFIRMED.equals(message.event().eventType())) {
                    var event = broker.payload(message, RentalEvents.Confirmed.class);
                    Inputs.required(event.bookingId(), event.gameId(), event.copyId(), event.slotId(),
                            event.pointId(), event.startsAt(), event.endsAt());
                    state.roster().put(event.bookingId(), event);
                }
            });
            return null;
        }), offset -> store.update(state -> {
            state.inbox().offset = offset;
            return null;
        }));
    }

    private boolean hasTime(Slot slot) {
        return !slot.startsAt().toInstant().isBefore(clock.instant().plus(2, ChronoUnit.MINUTES));
    }

    private static int remaining(State state, Slot slot) {
        long reserved = state.reservations().values().stream()
                .filter(reservation -> reservation.slotId().equals(slot.slotId())).count();
        return slot.capacity() - (int) reserved;
    }

    private static State seed(LocalDate today) {
        Map<UUID, Slot> slots = new HashMap<>();
        for (LocalDate day = today; day.isBefore(today.plusDays(90)); day = day.plusDays(1)) {
            for (int hour : List.of(17, 18)) {
                var startsAt = day.atTime(hour, 0).atZone(Inputs.MOSCOW).toOffsetDateTime();
                UUID id = UUID.nameUUIDFromBytes((DEMO_POINT.pointId() + "/" + startsAt).getBytes(StandardCharsets.UTF_8));
                slots.put(id, new Slot(id, DEMO_POINT.pointId(), day, startsAt, startsAt.plusMinutes(30),
                        hour == 17 ? 1 : 2));
            }
        }
        return new State(List.of(DEMO_POINT), slots, new HashMap<>(), new HashSet<>(), new HashMap<>(),
                new HashMap<>(), new Subscription.Inbox());
    }

    record Point(UUID pointId, String name, String address) {}
    record Slot(UUID slotId, UUID pointId, LocalDate date, OffsetDateTime startsAt, OffsetDateTime endsAt, int capacity) {}
    record SlotView(UUID pointId, UUID slotId, OffsetDateTime startsAt, OffsetDateTime endsAt, int remaining) {}
    record Request(UUID pointId, UUID slotId, LocalDate pickupDate) {}
    record Operation(UUID bookingId, Request request) {}
    record Reservation(UUID bookingId, UUID pointId, UUID slotId, OffsetDateTime startsAt, OffsetDateTime endsAt,
                       String key) {
        ReservationView view() {
            return new ReservationView(bookingId, pointId, slotId, startsAt, endsAt);
        }
    }

    record ReservationView(UUID bookingId, UUID pointId, UUID slotId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    record Roster(UUID bookingId, UUID gameId, UUID copyId, UUID slotId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    record State(List<Point> points, Map<UUID, Slot> slots, Map<UUID, Reservation> reservations, Set<UUID> closed,
                 Map<String, Operation> keys, Map<UUID, RentalEvents.Confirmed> roster, Subscription.Inbox inbox) {}
}
