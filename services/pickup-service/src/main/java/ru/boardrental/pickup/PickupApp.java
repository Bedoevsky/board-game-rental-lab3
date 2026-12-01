package ru.boardrental.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.RuntimeSettings;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

@SpringBootApplication
@EnableScheduling
@Import(HttpApi.class)
public class PickupApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(PickupApp.class, "pickup-service", args);
    }

    @Bean
    Pickup pickup(ObjectMapper mapper, @Value("${RENTAL_SERVICE_TOKEN:}") String token) {
        return new Pickup(RuntimeSettings.stateFile("pickup-service"), mapper, token, Clock.system(Inputs.MOSCOW));
    }
}

@RestController
class PickupApi {
    private final Pickup pickup;

    PickupApi(Pickup pickup) {
        this.pickup = pickup;
    }

    @GetMapping("/api/v1/pickup-points")
    Inputs.Page<Pickup.Point> points(@RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return pickup.points(page, size);
    }

    @GetMapping("/api/v1/pickup-slots")
    Inputs.Page<Pickup.SlotView> slots(@RequestParam UUID pointId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return pickup.slots(pointId, date, page, size);
    }

    @GetMapping("/api/v1/pickup-roster")
    Inputs.Page<Pickup.Roster> roster(@RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor,
            @RequestParam UUID pointId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        if (!pointId.equals(actor.staffPoint())) {
            throw ApiProblem.denied();
        }
        return pickup.roster(pointId, date, page, size);
    }

    @PutMapping("/internal/v1/pickup-reservations/{bookingId}")
    Pickup.ReservationView reserve(@PathVariable UUID bookingId, @RequestHeader("Idempotency-Key") UUID key,
                                   @RequestBody Pickup.Request request) {
        return pickup.reserve(bookingId, key.toString(), request).view();
    }

    @DeleteMapping("/internal/v1/pickup-reservations/{bookingId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID bookingId, @RequestHeader("Idempotency-Key") UUID key) {
        pickup.release(bookingId, key.toString());
    }
}
