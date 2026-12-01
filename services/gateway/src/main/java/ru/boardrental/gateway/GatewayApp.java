package ru.boardrental.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.boardrental.common.ApiProblem;
import ru.boardrental.common.HttpApi;
import ru.boardrental.common.RuntimeSettings;
import ru.boardrental.common.ServiceHttp;

import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootApplication
@Import(HttpApi.class)
public class GatewayApp {
    public static void main(String[] args) {
        RuntimeSettings.launch(GatewayApp.class, "gateway", args);
    }
}

@RestController
class GatewayApi {
    private static final Map<String, String> ROUTES = Map.of(
            "games", "catalog-service", "availability", "inventory-service", "bookings", "booking-service",
            "pickup-points", "pickup-service", "pickup-slots", "pickup-service", "pickup-roster", "pickup-service",
            "notifications", "notification-service");
    private static final List<String> HEADERS = List.of("Content-Type", "Location", "Retry-After", "WWW-Authenticate");
    private final Map<UUID, Window> windows = new HashMap<>();
    private final ServiceHttp http;
    private final String gatewayToken;

    GatewayApi(ObjectMapper mapper, @Value("${RENTAL_GATEWAY_TOKEN:}") String gatewayToken) {
        http = new ServiceHttp(mapper, "");
        this.gatewayToken = gatewayToken;
    }

    @GetMapping({"/api/v1/games", "/api/v1/availability", "/api/v1/bookings/{bookingId}", "/api/v1/pickup-points",
            "/api/v1/pickup-slots", "/api/v1/pickup-roster", "/api/v1/notifications"})
    ResponseEntity<byte[]> get(HttpServletRequest request, @RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor) {
        return forward(request, actor, null);
    }

    @PostMapping("/api/v1/bookings")
    ResponseEntity<byte[]> post(HttpServletRequest request, @RequestAttribute(HttpApi.ACTOR) HttpApi.Actor actor,
                                @RequestBody(required = false) byte[] body) {
        return forward(request, actor, body);
    }

    private ResponseEntity<byte[]> forward(HttpServletRequest incoming, HttpApi.Actor actor, byte[] body) {
        rateLimit(actor.id());
        String path = incoming.getRequestURI();
        String service = ROUTES.get(path.split("/")[3]);
        String query = incoming.getQueryString();
        String relativeUrl = query == null ? path : path + "?" + query;
        try {
            var forwarded = ServiceHttp.request(service, relativeUrl, 3000)
                    .header(HttpApi.PROXY_HEADER, gatewayToken)
                    .header("Authorization", incoming.getHeader("Authorization"));
            for (String name : List.of("Content-Type", "Idempotency-Key")) {
                String value = incoming.getHeader(name);
                if (value != null) {
                    forwarded.header(name, value);
                }
            }
            var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
            var result = http.send(forwarded.method(incoming.getMethod(), publisher).build());
            var response = ResponseEntity.status(result.statusCode());
            HEADERS.forEach(name -> result.headers().firstValue(name).ifPresent(value -> response.header(name, value)));
            return response.body(result.body());
        } catch (IllegalArgumentException failure) {
            throw ApiProblem.invalid("Некорректный адрес запроса.");
        } catch (ServiceHttp.Unavailable failure) {
            throw ApiProblem.unavailable();
        }
    }

    private synchronized void rateLimit(UUID id) {
        long minute = Instant.now().getEpochSecond() / 60;
        Window window = windows.get(id);
        if (window == null || window.minute() != minute) {
            windows.put(id, new Window(minute, 1));
            return;
        }
        if (window.count() >= 120) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Повторите запрос позже.");
        }
        windows.put(id, new Window(minute, window.count() + 1));
    }

    record Window(long minute, int count) {}
}
