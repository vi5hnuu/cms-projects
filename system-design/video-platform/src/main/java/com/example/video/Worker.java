package com.example.video;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Pulls jobs and runs them. Two loops per process here; in production, a fleet of these on many machines,
 * all pulling from the same table. Nothing is kept in memory between jobs, so killing a worker at any
 * point only costs the job in hand, which another worker takes over when its lease runs out.
 */
@Component
public class Worker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(Worker.class);
    private static final int LOOPS = 2;

    private final JobQueue queue;
    private final List<Task> tasks;
    private final boolean enabled;
    private volatile boolean running;

    Worker(JobQueue queue, List<Task> tasks, @Value("${worker.enabled}") boolean enabled) {
        this.queue = queue;
        this.tasks = tasks;
        this.enabled = enabled;
    }

    /** Claims and runs one job; false if nothing was runnable. Tests call this directly. */
    public boolean runOnce() {
        Optional<Job> claimed = queue.claim();
        if (claimed.isEmpty()) return false;
        run(claimed.get());
        return true;
    }

    /** Runs a claimed job to its outcome: done (with follow-up steps), retry later, or failed. */
    public void run(Job job) {
        if (job.attempt() > JobQueue.MAX_ATTEMPTS) {                       // lease expired once too often
            queue.fail(job, "gave up after " + JobQueue.MAX_ATTEMPTS + " attempts", true);
            return;
        }
        Task task = tasks.stream().filter(t -> t.handles(job.name())).findFirst().orElseThrow();
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("job-" + job.id() + "-");
            Task.Result result = task.run(job, workDir);
            if (!queue.complete(job, result.output(), result.next()))
                log.warn("{} {}: attempt {} lost its lease; result discarded", job.videoId(), job.name(), job.attempt());
        } catch (Task.PermanentFailure e) {
            queue.fail(job, e.getMessage(), true);
        } catch (Exception e) {
            log.warn("{} {}: attempt {} failed: {}", job.videoId(), job.name(), job.attempt(), e.toString());
            queue.fail(job, e.toString(), false);
        } finally {
            deleteQuietly(workDir);
        }
    }

    private void loop() {
        while (running) {
            try {
                if (!runOnce()) Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {                               // e.g. database briefly unreachable
                log.warn("worker loop: {}", e.toString());
                try { Thread.sleep(1000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    @Override
    public void start() {
        if (!enabled) return;
        running = true;
        for (int i = 0; i < LOOPS; i++) Thread.ofVirtual().name("worker-" + i).start(this::loop);
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (Exception ignored) {
            // temp files; the OS cleans up eventually
        }
    }
}
