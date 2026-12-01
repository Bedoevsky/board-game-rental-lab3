package ru.boardrental.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.JsonStore;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

final class Inventory {
    private final JsonStore<State> store;

    Inventory(Path path, ObjectMapper mapper) {
        store = new JsonStore<>(path, mapper, State.class, () -> new State(List.of(
                new Copy(UUID.fromString("40cd218d-c80a-4d82-9686-d668aff44d10"),
                        UUID.fromString("e9dc293a-c426-44bb-99fb-97b57a406138"), HttpApi.DEMO_POINT),
                new Copy(UUID.fromString("40cd218d-c80a-4d82-9686-d668aff44d11"),
                        UUID.fromString("e9dc293a-c426-44bb-99fb-97b57a406139"), HttpApi.DEMO_POINT)),
                new HashMap<>(), new HashSet<>(), new HashMap<>()));
    }

    boolean available(Request request) {
        validate(request);
        return store.read(state -> freeCopy(state, request).isPresent());
    }

    Reservation reserve(UUID bookingId, String key, Request request) {
        Inputs.key(key);
        validate(request);
        return store.update(state -> {
            if (state.closed().contains(bookingId)) {
                throw ApiProblem.conflict("RESERVATION_CLOSED", "Шаг резерва уже закрыт.");
            }
            var operation = new Operation(bookingId, request);
            Inputs.sameOperation(state.keys().get(key), operation);
            Reservation previous = state.reservations().get(bookingId);
            if (previous != null) {
                Inputs.sameOperation(state.keys().get(previous.key()), operation);
                Inputs.sameOperation(previous.key(), key);
                return previous;
            }
            Copy copy = freeCopy(state, request).orElseThrow(() ->
                    ApiProblem.conflict("NO_COPY", "Свободный экземпляр не найден."));
            var reservation = new Reservation(bookingId, copy.copyId(), request.gameId(), request.pointId(),
                    request.startsOn(), request.endsOn(), key);
            state.reservations().put(bookingId, reservation);
            state.keys().put(key, operation);
            return reservation;
        });
    }

    void release(UUID bookingId, String key) {
        Inputs.key(key);
        store.update(state -> {
            var operation = new Operation(bookingId, null);
            Inputs.sameOperation(state.keys().get(key), operation);
            state.reservations().remove(bookingId);
            state.closed().add(bookingId);
            state.keys().put(key, operation);
            return null;
        });
    }

    private static Optional<Copy> freeCopy(State state, Request request) {
        return state.copies().stream()
                .filter(copy -> copy.gameId().equals(request.gameId()) && copy.pointId().equals(request.pointId()))
                .filter(copy -> state.reservations().values().stream().noneMatch(reservation ->
                        copy.copyId().equals(reservation.copyId()) && Inputs.overlaps(reservation.startsOn(),
                                reservation.endsOn(), request.startsOn(), request.endsOn())))
                .findFirst();
    }

    private static void validate(Request request) {
        Inputs.required(request.gameId(), request.pointId());
        Inputs.days(request.startsOn(), request.endsOn());
    }

    record Request(UUID gameId, UUID pointId, LocalDate startsOn, LocalDate endsOn) {}
    record Copy(UUID copyId, UUID gameId, UUID pointId) {}
    record Reservation(UUID bookingId, UUID copyId, UUID gameId, UUID pointId, LocalDate startsOn, LocalDate endsOn,
                       String key) {
        View view() {
            return new View(bookingId, copyId, gameId, pointId, startsOn, endsOn);
        }
    }

    record View(UUID bookingId, UUID copyId, UUID gameId, UUID pointId, LocalDate startsOn, LocalDate endsOn) {}
    record Operation(UUID bookingId, Request request) {}
    record State(List<Copy> copies, Map<UUID, Reservation> reservations, Set<UUID> closed, Map<String, Operation> keys) {}
}
