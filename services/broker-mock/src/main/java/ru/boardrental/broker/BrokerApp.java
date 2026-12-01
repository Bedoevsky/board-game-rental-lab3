package ru.boardrental.broker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.JsonStore;
import ru.boardrental.common.RentalEvents;
import ru.boardrental.common.RuntimeSettings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@SpringBootApplication
@Import(HttpApi.class)
public class BrokerApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(BrokerApp.class, "broker-mock", args);
    }
}

@RestController
class BrokerApi {
    private static final Set<String> TOPICS = Set.of(RentalEvents.TOPIC,
            RentalEvents.TOPIC + ".pickup.dlt", RentalEvents.TOPIC + ".notification.dlt");
    private final JsonStore<Journal> store;

    BrokerApi(ObjectMapper mapper) {
        store = new JsonStore<>(RuntimeSettings.stateFile("broker-mock"), mapper, Journal.class,
                () -> new Journal(new HashMap<>()));
    }

    @PostMapping("/internal/v1/topics/{topic}/{key}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void append(@PathVariable String topic, @PathVariable UUID key, @RequestBody RentalEvents.Event event) {
        checkTopic(topic);
        event.validate(key);
        store.update(journal -> {
            var messages = journal.topics().computeIfAbsent(topic, ignored -> new ArrayList<>());
            messages.add(new RentalEvents.Message(messages.size() + 1L, key, event));
            return null;
        });
    }

    @GetMapping("/internal/v1/topics/{topic}")
    ResponseEntity<RentalEvents.Message> next(@PathVariable String topic, @RequestParam long after) {
        checkTopic(topic);
        if (after < 0) {
            throw ApiProblem.invalid("Смещение должно быть неотрицательным.");
        }
        return store.read(journal -> {
            var messages = journal.topics().getOrDefault(topic, List.of());
            if (after >= messages.size()) {
                return ResponseEntity.noContent().build();
            }
            return ResponseEntity.ok(messages.get((int) after));
        });
    }

    private static void checkTopic(String topic) {
        if (!TOPICS.contains(topic)) {
            throw new ApiProblem(HttpStatus.NOT_FOUND, "TOPIC_NOT_FOUND", "Топик отсутствует.");
        }
    }

    record Journal(Map<String, List<RentalEvents.Message>> topics) {}
}
