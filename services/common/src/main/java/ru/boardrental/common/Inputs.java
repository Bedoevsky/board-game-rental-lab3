package ru.boardrental.common;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

public final class Inputs {
    public static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");

    private Inputs() {}

    public static void required(Object... values) {
        for (Object value : values) {
            if (value == null) {
                throw ApiProblem.invalid("Заполните все обязательные поля.");
            }
        }
    }

    public static String key(String value) {
        if (value == null || value.isBlank()) {
            throw ApiProblem.invalid("Укажите Idempotency-Key.");
        }
        return value;
    }

    public static long days(LocalDate startsOn, LocalDate endsOn) {
        required(startsOn, endsOn);
        long days = ChronoUnit.DAYS.between(startsOn, endsOn);
        if (days < 1 || days > 7) {
            throw ApiProblem.invalid("Период проката должен составлять от одного до семи дней.");
        }
        return days;
    }

    public static boolean overlaps(LocalDate firstStart, LocalDate firstEnd, LocalDate secondStart, LocalDate secondEnd) {
        return firstStart.isBefore(secondEnd) && secondStart.isBefore(firstEnd);
    }

    public static <T> Page<T> page(List<T> ordered, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiProblem.invalid("Ожидаются page ≥ 0 и size от 1 до 100.");
        }
        int start = (int) Math.min((long) page * size, ordered.size());
        return new Page<>(page, size, ordered.size(), ordered.subList(start, (int) Math.min((long) start + size, ordered.size())));
    }

    public static void sameOperation(Object previous, Object requested) {
        if (previous != null && !Objects.equals(previous, requested)) {
            throw ApiProblem.conflict("IDEMPOTENCY_CONFLICT", "Ключ уже использован для другой операции.");
        }
    }

    public record Page<T>(int page, int size, long totalElements, List<T> items) {}
}
