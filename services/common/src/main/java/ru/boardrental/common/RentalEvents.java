package ru.boardrental.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class RentalEvents {
    public static final String TOPIC = "rental.booking.events.v1";
    public static final String CONFIRMED = "booking.confirmed";
    public static final String CANCELLED = "booking.cancelled";

    private RentalEvents() {}

    public record Event(UUID eventId, String eventType, Instant occurredAt, int schemaVersion, UUID correlationId,
                        JsonNode payload) {
        public void validate(UUID key) {
            Inputs.required(eventId, eventType, occurredAt, correlationId, payload);
            if (schemaVersion != 1 || !correlationId.equals(key)
                    || !correlationId.toString().equals(payload.path("bookingId").asText())
                    || !(CONFIRMED.equals(eventType) || CANCELLED.equals(eventType))) {
                throw ApiProblem.invalid("Некорректный конверт события бронирования.");
            }
        }
    }

    public record Confirmed(UUID bookingId, UUID userId, UUID gameId, UUID pointId, UUID slotId, UUID copyId,
                            LocalDate startsOn, LocalDate endsOn, OffsetDateTime startsAt, OffsetDateTime endsAt,
                            long totalPriceKopecks, String currency) {}
    public record Cancelled(UUID bookingId, UUID userId, String failureCode) {}
    public record Message(long offset, UUID key, Event event) {}

    public static final class Broker {
        private final ServiceHttp http;
        private final ObjectMapper mapper;

        public Broker(ObjectMapper mapper, String serviceToken) {
            this.mapper = mapper;
            this.http = new ServiceHttp(mapper, serviceToken);
        }

        public Event event(String type, UUID bookingId, Instant now, Object payload) {
            return new Event(UUID.randomUUID(), type, now, 1, bookingId, mapper.valueToTree(payload));
        }

        public void publish(Event event) {
            publish(TOPIC, event.correlationId(), event);
        }

        public void publish(String topic, UUID key, Event event) {
            var response = http.call("broker-mock", "/internal/v1/topics/" + topic + "/" + key, "POST", event, null);
            if (response.statusCode() != 202) {
                throw new ServiceHttp.Unavailable("Broker publish returned " + response.statusCode());
            }
        }

        public Message next(long after) {
            var response = http.call("broker-mock", "/internal/v1/topics/" + TOPIC + "?after=" + after, "GET", null, null);
            return switch (response.statusCode()) {
                case 200 -> http.json(response, Message.class);
                case 204 -> null;
                default -> throw new ServiceHttp.Unavailable("Broker read returned " + response.statusCode());
            };
        }

        public <T> T payload(Message message, Class<T> type) {
            message.event().validate(message.key());
            return mapper.convertValue(message.event().payload(), type);
        }
    }
}
