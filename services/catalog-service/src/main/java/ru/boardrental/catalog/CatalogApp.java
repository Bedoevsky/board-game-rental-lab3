package ru.boardrental.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.Inputs;
import ru.boardrental.common.JsonStore;
import ru.boardrental.common.RuntimeSettings;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@SpringBootApplication
@Import(HttpApi.class)
public class CatalogApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(CatalogApp.class, "catalog-service", args);
    }
}

@RestController
class CatalogApi {
    private final JsonStore<Catalog> store;

    CatalogApi(ObjectMapper mapper) {
        store = new JsonStore<>(RuntimeSettings.stateFile("catalog-service"), mapper, Catalog.class, () -> new Catalog(List.of(
                new Game(UUID.fromString("e9dc293a-c426-44bb-99fb-97b57a406138"), "Каркассон", 2, 5, 4, 35000, "RUB"),
                new Game(UUID.fromString("e9dc293a-c426-44bb-99fb-97b57a406139"), "Крылья", 1, 5, 1, 45000, "RUB"))));
    }

    @GetMapping("/api/v1/games")
    Inputs.Page<Game> games(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return store.read(catalog -> Inputs.page(catalog.games().stream()
                .sorted(Comparator.comparing(Game::name).thenComparing(Game::gameId)).toList(), page, size));
    }

    @GetMapping("/internal/v1/games/{gameId}/tariff")
    Tariff tariff(@PathVariable UUID gameId) {
        return store.read(catalog -> catalog.games().stream().filter(game -> game.gameId().equals(gameId))
                .map(game -> new Tariff(gameId, game.tariffVersion(), game.dailyPriceKopecks(), game.currency()))
                .findFirst().orElseThrow(() -> new ApiProblem(HttpStatus.NOT_FOUND, "GAME_UNAVAILABLE",
                        "Действующий тариф для игры не найден.")));
    }

    record Catalog(List<Game> games) {}
    record Game(UUID gameId, String name, int minPlayers, int maxPlayers,
                int tariffVersion, long dailyPriceKopecks, String currency) {}
    record Tariff(UUID gameId, int tariffVersion, long dailyPriceKopecks, String currency) {}
}
