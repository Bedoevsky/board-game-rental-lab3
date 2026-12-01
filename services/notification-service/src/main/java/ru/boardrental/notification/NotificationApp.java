package ru.boardrental.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.JsonStore;
import ru.boardrental.common.RentalEvents;
import ru.boardrental.common.RuntimeSettings;
import ru.boardrental.common.Subscription;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@SpringBootApplication
@EnableScheduling
@Import(HttpApi.class)
public class NotificationApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(NotificationApp.class, "notification-service", args);
    }
}

@RestController
class NotificationApi {
    private static final Logger log = LoggerFactory.getLogger(NotificationApi.class);
    private final JsonStore<State> store;
    private final RentalEvents.Broker broker;
    private final Subscription subscription;

    NotificationApi(ObjectMapper mapper, @Value("${RENTAL_SERVICE_TOKEN:}") String token) {
        store = new JsonStore<>(RuntimeSettings.stateFile("notification-service"), mapper, State.class,
                () -> new State(new HashMap<>(), new Subscription.Inbox()));
        broker = new RentalEvents.Broker(mapper, token);
        subscription = new Subscription(broker, RentalEvents.TOPIC + ".notification.dlt");
    }

    @GetMapping("/api/v1/notifications")
    Inputs.Page<Notification> list(@RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return store.read(state -> Inputs.page(state.notifications().values().stream()
                .filter(entry -> entry.owner().equals(actor.id())).map(Entry::notification)
                .sorted(Comparator.comparing(Notification::createdAt).thenComparing(Notification::notificationId).reversed())
                .toList(), page, size));
    }

    @Scheduled(fixedDelay = 350)
    void consumeEvents() {
        subscription.poll(() -> store.read(state -> state.inbox().offset), message -> store.update(state -> {
            state.inbox().consume(message, () -> createNotification(state, message));
            return null;
        }), offset -> store.update(state -> {
            state.inbox().offset = offset;
            return null;
        }));
    }

    private void createNotification(State state, RentalEvents.Message message) {
        UUID id = message.event().eventId();
        Instant createdAt = Instant.now();
        boolean confirmed = RentalEvents.CONFIRMED.equals(message.event().eventType());
        if (confirmed) {
            var event = broker.payload(message, RentalEvents.Confirmed.class);
            Inputs.required(event.bookingId(), event.userId(), event.startsAt());
            add(state, id, event.userId(), event.bookingId(), "BOOKING_CONFIRMED",
                    "Бронь подтверждена. Начало выдачи: " + event.startsAt().atZoneSameInstant(Inputs.MOSCOW).toOffsetDateTime(), createdAt);
            return;
        }
        var event = broker.payload(message, RentalEvents.Cancelled.class);
        Inputs.required(event.bookingId(), event.userId(), event.failureCode());
        add(state, id, event.userId(), event.bookingId(), "BOOKING_CANCELLED",
                "Бронь отменена. Причина: " + event.failureCode(), createdAt);
    }

    private static void add(State state, UUID id, UUID user, UUID booking, String type, String message, Instant time) {
        String delivery = user.equals(HttpApi.CLIENT) ? "PENDING" : "NOT_LINKED";
        state.notifications().put(id, new Entry(user, new Notification(id, booking, type, message, time, delivery)));
    }

    @Scheduled(fixedDelay = 500)
    void sendToTelegramMock() {
        var pending = store.read(state -> state.notifications().values().stream()
                .filter(entry -> entry.notification().telegramStatus().equals("PENDING")).findFirst().orElse(null));
        if (pending == null) {
            return;
        }
        var note = pending.notification();
        log.info("Telegram mock accepted {} for booking {}", note.type(), note.bookingId());
        store.update(state -> {
            var delivered = new Notification(note.notificationId(), note.bookingId(), note.type(), note.message(),
                    note.createdAt(), "SENT");
            state.notifications().put(note.notificationId(), new Entry(pending.owner(), delivered));
            return null;
        });
    }

    record State(Map<UUID, Entry> notifications, Subscription.Inbox inbox) {}
    record Entry(UUID owner, Notification notification) {}
    record Notification(UUID notificationId, UUID bookingId, String type, String message, Instant createdAt,
                        String telegramStatus) {}
}
