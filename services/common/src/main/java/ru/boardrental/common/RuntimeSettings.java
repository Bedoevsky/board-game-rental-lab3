package ru.boardrental.common;

import org.springframework.boot.SpringApplication;
import java.nio.file.Path;
import java.util.Map;

public final class RuntimeSettings {
    private static final Map<String, Integer> OFFSETS = Map.of(
            "gateway", 0, "catalog-service", 1, "inventory-service", 2, "booking-service", 3,
            "pickup-service", 4, "notification-service", 5, "broker-mock", 6);

    private RuntimeSettings() {}

    public static void launch(Class<?> appClass, String service, String[] args) {
        var app = new SpringApplication(appClass);
        app.setDefaultProperties(Map.of(
                "spring.application.name", service,
                "server.address", "127.0.0.1",
                "server.port", port(service),
                "spring.jackson.deserialization.fail-on-unknown-properties", true,
                "spring.jackson.default-property-inclusion", "non_null"));
        app.run(args);
    }

    public static int port(String service) {
        return Integer.parseInt(System.getenv().getOrDefault("RENTAL_PORT_BASE", "18080")) + OFFSETS.get(service);
    }

    public static String url(String service) {
        return "http://127.0.0.1:" + port(service);
    }

    public static Path stateFile(String service) {
        return Path.of(System.getenv().getOrDefault("RENTAL_DATA_DIR", "var"), service + ".json");
    }
}
