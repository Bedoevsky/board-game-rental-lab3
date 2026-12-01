package ru.boardrental.common;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Function;
import java.util.function.Supplier;

/** A single process owns the file. Mutations are serialized and committed by atomic replacement. */
public final class JsonStore<T> {
    private final Path path;
    private final ObjectMapper mapper;
    private final Class<T> type;

    public JsonStore(Path path, ObjectMapper mapper, Class<T> type, Supplier<T> seed) {
        this.path = path.toAbsolutePath();
        this.mapper = mapper;
        this.type = type;
        try {
            Files.createDirectories(this.path.getParent());
            if (!Files.exists(this.path)) {
                replace(seed.get());
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    public synchronized <R> R read(Function<T, R> reader) {
        try {
            return reader.apply(mapper.readValue(path.toFile(), type));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    public synchronized <R> R update(Function<T, R> transaction) {
        try {
            T state = mapper.readValue(path.toFile(), type);
            R result = transaction.apply(state);
            replace(state);
            return result;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void replace(T state) throws IOException {
        Path pending = Files.createTempFile(path.getParent(), type.getSimpleName(), ".tmp");
        try {
            mapper.writeValue(pending.toFile(), state);
            Files.move(pending, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
