package ru.boardrental.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class ServiceHttp {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build();
    private final ObjectMapper mapper;
    private final String serviceToken;

    public ServiceHttp(ObjectMapper mapper, String serviceToken) {
        this.mapper = mapper;
        this.serviceToken = serviceToken;
    }

    public HttpResponse<byte[]> call(String service, String path, String method, Object body, String key) {
        var request = request(service, path, 800).header("Authorization", "Bearer " + serviceToken);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        try {
            var publisher = body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body));
            if (body != null) {
                request.header("Content-Type", "application/json");
            }
            return send(request.method(method, publisher).build());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not encode service request", failure);
        }
    }

    public <T> T json(HttpResponse<byte[]> response, Class<T> type) {
        try {
            return mapper.readValue(response.body(), type);
        } catch (IOException failure) {
            throw new Unavailable(failure);
        }
    }

    public HttpResponse<byte[]> send(HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new Unavailable(failure);
        } catch (IOException failure) {
            throw new Unavailable(failure);
        }
    }

    public static HttpRequest.Builder request(String service, String path, int timeoutMillis) {
        return HttpRequest.newBuilder(URI.create(RuntimeSettings.url(service) + path))
                .timeout(Duration.ofMillis(timeoutMillis));
    }

    public static final class Unavailable extends RuntimeException {
        public Unavailable(String detail) { super(detail); }
        public Unavailable(Throwable failure) { super(failure); }
    }
}
