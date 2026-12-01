package ru.boardrental.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.RuntimeSettings;

import java.time.LocalDate;
import java.util.UUID;

@SpringBootApplication
@Import(HttpApi.class)
public class InventoryApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(InventoryApp.class, "inventory-service", args);
    }

    @Bean
    Inventory inventory(ObjectMapper mapper) {
        return new Inventory(RuntimeSettings.stateFile("inventory-service"), mapper);
    }
}

@RestController
class InventoryApi {
    private final Inventory inventory;

    InventoryApi(Inventory inventory) {
        this.inventory = inventory;
    }

    @GetMapping("/api/v1/availability")
    Availability availability(@RequestParam UUID gameId, @RequestParam UUID pointId,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startsOn,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endsOn) {
        var request = new Inventory.Request(gameId, pointId, startsOn, endsOn);
        return new Availability(gameId, pointId, startsOn, endsOn, inventory.available(request));
    }

    @PutMapping("/internal/v1/inventory-reservations/{bookingId}")
    Inventory.View reserve(@PathVariable UUID bookingId, @RequestHeader("Idempotency-Key") UUID key,
                                  @RequestBody Inventory.Request request) {
        return inventory.reserve(bookingId, key.toString(), request).view();
    }

    @DeleteMapping("/internal/v1/inventory-reservations/{bookingId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID bookingId, @RequestHeader("Idempotency-Key") UUID key) {
        inventory.release(bookingId, key.toString());
    }

    record Availability(UUID gameId, UUID pointId, LocalDate startsOn, LocalDate endsOn, boolean available) {}
}
