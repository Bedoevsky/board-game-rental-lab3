package ru.boardrental.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@Import({HttpApi.Errors.class, HttpApi.Health.class})
public class HttpApi implements WebMvcConfigurer {
    public static final String ACTOR = "rentalActor";
    public static final String PROXY_HEADER = "X-Rental-Proxy";
    public static final UUID CLIENT = UUID.fromString("817dd73d-633e-4acd-aa8c-aca61b9e3d8a");
    public static final UUID OTHER_CLIENT = UUID.fromString("817dd73d-633e-4acd-aa8c-aca61b9e3d8b");
    public static final UUID DEMO_POINT = UUID.fromString("138bcbd1-96dc-42ff-aafc-827f5ac4e521");

    private final boolean gateway;
    private final String gatewayToken;
    private final String serviceToken;

    public HttpApi(@Value("${spring.application.name}") String service,
                   @Value("${RENTAL_GATEWAY_TOKEN:}") String gatewayToken,
                   @Value("${RENTAL_SERVICE_TOKEN:}") String serviceToken) {
        this.gateway = service.equals("gateway");
        this.gatewayToken = gatewayToken;
        this.serviceToken = serviceToken;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                String authorization = request.getHeader("Authorization");
                if (authorization == null || !authorization.startsWith("Bearer ")) {
                    throw unauthenticated();
                }
                String token = authorization.substring("Bearer ".length());
                if (request.getRequestURI().startsWith("/internal/")) {
                    if (matches(serviceToken, token)) {
                        return true;
                    }
                    if (demoActor(token) != null) {
                        throw ApiProblem.denied();
                    }
                    throw unauthenticated();
                }
                Actor actor = demoActor(token);
                if (actor == null) {
                    if (matches(serviceToken, token)) {
                        throw ApiProblem.denied();
                    }
                    throw unauthenticated();
                }
                if (!gateway && !matches(gatewayToken, request.getHeader(PROXY_HEADER))) {
                    throw ApiProblem.denied();
                }
                request.setAttribute(ACTOR, actor);
                return true;
            }
        }).addPathPatterns("/api/**", "/internal/**");
    }

    private static boolean matches(String expected, String supplied) {
        return !expected.isBlank() && supplied != null &&
                MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static Actor demoActor(String token) {
        return switch (token) {
            case "demo-client" -> new Actor(CLIENT, null);
            case "demo-other-client" -> new Actor(OTHER_CLIENT, null);
            case "demo-staff" -> new Actor(UUID.fromString("817dd73d-633e-4acd-aa8c-aca61b9e3d8c"), DEMO_POINT);
            default -> null;
        };
    }

    private static ApiProblem unauthenticated() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Предъявите действительный учебный токен.");
    }

    public record Actor(UUID id, UUID staffPoint) {}

    @RestController
    public static class Health {
        @GetMapping("/health")
        public Map<String, String> health() {
            return Map.of("status", "UP");
        }
    }

    @RestControllerAdvice
    public static class Errors {
        @ExceptionHandler(ApiProblem.class)
        public ResponseEntity<ProblemBody> problem(ApiProblem failure) {
            String type = failure.code().toLowerCase(Locale.ROOT).replace('_', '-');
            var body = new ProblemBody("https://problem.board-rental.example/" + type,
                    failure.status().getReasonPhrase(), failure.status().value(),
                    failure.code(), failure.getMessage(), UUID.randomUUID().toString().replace("-", ""));
            var response = ResponseEntity.status(failure.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
            if (failure.status() == HttpStatus.UNAUTHORIZED) {
                response.header("WWW-Authenticate", "Bearer");
            }
            return response.body(body);
        }

        @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestValueException.class,
                MethodArgumentTypeMismatchException.class})
        public ResponseEntity<ProblemBody> invalidRequest() {
            return problem(ApiProblem.invalid("Проверьте параметры, формат и обязательные поля."));
        }

        @ExceptionHandler(UncheckedIOException.class)
        public ResponseEntity<ProblemBody> storageUnavailable(UncheckedIOException failure) {
            LoggerFactory.getLogger(Errors.class).error("Service storage unavailable", failure);
            return problem(ApiProblem.unavailable());
        }
    }

    public record ProblemBody(String type, String title, int status, String code, String detail, String traceId) {}
}
