package com.example.wallet;

import com.example.wallet.WalletState.Outgoing;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One partition: a slice of the wallets, one thread, state in memory, an event log on disk.
 * The thread decides a batch of commands, applies their events at once (so later commands see
 * them), writes the whole batch with one append and one fsync, and only then replies.
 * Replication is left out: the design runs this loop as the leader of a Raft group.
 */
public class Partition implements PartitionClient, AutoCloseable {
    static final int MAX_BATCH = 1_000;
    static final Duration MAX_WAIT = Duration.ofMillis(1);
    static final long SNAPSHOT_EVERY = 1_000;

    private final int id;
    private final Path dir;
    private final WalletMachine machine;
    private final Duration callTimeout;

    private volatile Inbox inbox;
    private volatile EventLog log;
    private volatile boolean running;
    private WalletState state;
    private Snapshots snapshots;
    private Thread thread;

    public Partition(int id, Path dir, Clock clock, Duration callTimeout) {
        this.id = id;
        this.dir = dir;
        this.machine = new WalletMachine(clock);
        this.callTimeout = callTimeout;
    }

    /** Starts (or restarts): load the latest snapshot, replay the log after it, then serve. */
    public synchronized void start() {
        snapshots = new Snapshots(dir.resolve("partition-" + id + ".snapshot.json"));
        log = openLog(dir.resolve("partition-" + id + ".log"));
        state = rebuild(snapshots, log.recovered());
        inbox = new Inbox();
        running = true;
        thread = Thread.ofPlatform().name("partition-" + id).start(this::run);
    }

    static WalletState rebuild(Snapshots snapshots, List<Event> events) {
        Optional<Snapshots.Saved> saved = snapshots.load();
        WalletState rebuilt = saved.map(Snapshots.Saved::state).orElseGet(WalletState::new);
        long from = saved.map(Snapshots.Saved::position).orElse(0L);
        events.subList((int) from, events.size()).forEach(rebuilt::apply);
        return rebuilt;
    }

    protected EventLog openLog(Path path) {
        return new EventLog(path);
    }

    private void run() {
        List<Pending> batch = List.of();
        try {
            while (running) {
                batch = inbox.drain(MAX_BATCH, MAX_WAIT);   // full batch or a short wait, whichever first
                for (Pending p : batch) {
                    Decision d = machine.decide(state, p.command()); // all the rules; stamps the time
                    d.events().forEach(state::apply);                // later commands in the batch see the effect
                    p.record(d);                                     // the reply waits
                }
                long last = log.append(Pending.eventsOf(batch));     // one sequential write
                log.sync();                                          // one fdatasync for the whole batch
                batch.forEach(Pending::reply);                       // nothing leaves before the log is durable
                if (last - snapshots.lastPosition() >= SNAPSHOT_EVERY) snapshots.requestAt(last, state);
                batch = List.of();
            }
        } catch (InterruptedException | RuntimeException e) {
            // Fail-stop: an I/O error (or a crash) mid-batch. The in-memory state may hold events
            // the log never got, so it is thrown away; nobody in this batch was told anything.
            running = false;
        } finally {
            batch.forEach(p -> p.fail("partition stopped"));
            inbox.close();
        }
    }

    /** Simulates the machine dying: the thread, the memory and the unsynced page cache are gone. */
    public synchronized void crash() {
        stopThread(true);
        log.close();
        log.loseUnsynced();
        state = null;
    }

    @Override
    public synchronized void close() {
        if (thread != null) {
            stopThread(false);
            log.close();
        }
    }

    private void stopThread(boolean interrupt) {
        running = false;
        if (interrupt) {
            thread.interrupt();
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isRunning() {
        return running;
    }

    /** The state's hash and money totals, computed on the partition's thread (for audits and tests). */
    public WalletState.Totals totals() {
        return ask(new Command.Totals());
    }

    @SuppressWarnings("unchecked")
    private <T> T ask(Command command) {
        if (!running) {
            throw new NoAnswer("partition " + id + " is down");
        }
        try {
            return (T) inbox.offer(command).get(callTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new NoAnswer("partition " + id + " did not answer within " + callTimeout);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof NoAnswer n ? n : new NoAnswer(e.getCause().toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NoAnswer("interrupted");
        }
    }

    @Override public void open(String wallet) { ask(new Command.Open(wallet)); }

    @Override public TopUpResult topUp(String topUpId, String wallet, long cents) {
        return ask(new Command.TopUp(topUpId, wallet, cents));
    }

    @Override public DebitResult debit(String transferId, String from, String to, long cents) {
        return ask(new Command.Debit(transferId, from, to, cents));
    }

    @Override public DebitResult abort(String transferId) { return ask(new Command.Abort(transferId)); }

    @Override public CreditResult credit(String transferId, String to, long cents) {
        return ask(new Command.Credit(transferId, to, cents));
    }

    @Override public DebitResult cancel(String transferId) { return ask(new Command.Cancel(transferId)); }

    @Override public void finishLater(String transferId) {
        if (running) {
            inbox.offer(new Command.Finish(transferId));
        }
    }

    @Override public Optional<Long> balance(String wallet) { return ask(new Command.Balance(wallet)); }

    @Override public Optional<Outgoing> status(String transferId) { return ask(new Command.Status(transferId)); }

    @Override public List<Outgoing> pendingBefore(long at) { return ask(new Command.PendingBefore(at)); }

    @Override public List<Event> durableEvents() {
        if (!running) {
            throw new NoAnswer("partition " + id + " is down");
        }
        return log.readDurable();
    }
}
