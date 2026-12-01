package ru.boardrental.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.RuntimeSettings;

import java.net.URI;
import java.time.Clock;
import java.util.UUID;

@SpringBootApplication
@EnableScheduling
@Import(HttpApi.class)
public class BookingApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(BookingApp.class, "booking-service", args);
    }

    @Bean
    Booking booking(ObjectMapper mapper, @Value("${RENTAL_SERVICE_TOKEN:}") String token) {
        return new Booking(RuntimeSettings.stateFile("booking-service"), mapper, token, Clock.systemUTC());
    }
}

@RestController
class BookingApi {
    private final Booking booking;

    BookingApi(Booking booking) {
        this.booking = booking;
    }

    @PostMapping("/api/v1/bookings")
    ResponseEntity<Accepted> create(@RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor,
                                     @RequestHeader("Idempotency-Key") UUID key, @RequestBody Booking.Request request) {
        UUID id = booking.submit(actor.id(), key, request);
        String url = "/api/v1/bookings/" + id;
        return ResponseEntity.accepted().location(URI.create(url)).body(new Accepted(id, "PENDING", url));
    }

    @GetMapping("/api/v1/bookings/{bookingId}")
    Booking.View status(@RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor, @PathVariable UUID bookingId) {
        return booking.status(actor.id(), bookingId);
    }

    record Accepted(UUID bookingId, String status, String statusUrl) {}
}
