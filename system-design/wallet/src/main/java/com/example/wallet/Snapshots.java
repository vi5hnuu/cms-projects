package com.example.wallet;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/**
 * The partition's state at a log position, with its hash. Derived data: a snapshot that is missing
 * or whose hash doesn't match its content is ignored, and the log is replayed from the start.
 */
public final class Snapshots {

    public record Saved(long position, String hash, WalletState state) {}

    private final Path file;
    private long lastPosition;

    public Snapshots(Path file) {
        this.file = file;
    }

    public Optional<Saved> load() {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            Saved saved = Json.MAPPER.readValue(file.toFile(), Saved.class);
            if (!saved.state().hash().equals(saved.hash())) {
                return Optional.empty();
            }
            lastPosition = saved.position();
            return Optional.of(saved);
        } catch (RuntimeException e) {                   // unreadable: same as missing
            return Optional.empty();
        }
    }

    public long lastPosition() {
        return lastPosition;
    }

    /**
     * Writes the state as of {@code position}. Here the partition's own thread does it (the state
     * is small); in the design a follower does, so the leader never pauses.
     */
    public void requestAt(long position, WalletState state) {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(tmp, Json.MAPPER.writeValueAsBytes(new Saved(position, state.hash(), state)));
            try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                c.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        lastPosition = position;
    }
}
