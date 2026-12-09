package com.example.scheduler;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The timer's fire step for one shard (article 359's runnable, article 360's key lines). The runs table is the ready
 * queue, so checking the lease, inserting runs and advancing schedules commit together, or not at all.
 */
@Service
public class FireStep {
    private final ShardLeases leases;
    private final Schedules schedules;
    private final MissedPolicy missedPolicy;
    private final Runs runs;
    private final NextFire nextFire;

    public FireStep(ShardLeases leases, Schedules schedules, MissedPolicy missedPolicy, Runs runs, NextFire nextFire) {
        this.leases = leases;
        this.schedules = schedules;
        this.missedPolicy = missedPolicy;
        this.runs = runs;
        this.nextFire = nextFire;
    }

    @Transactional
    public List<String> fire(int shard, long leaseToken) {
        leases.requireCurrent(shard, leaseToken);             // SELECT ... FOR SHARE; throws StaleLeaseException
        List<DueSchedule> due = schedules.lockDue(shard, 1000); // due by the database clock, FOR UPDATE SKIP LOCKED
        List<String> fired = new ArrayList<>();
        for (DueSchedule d : due) {
            for (Occurrence o : missedPolicy.occurrencesToRun(d)) {   // latest / all / none
                runs.insertReady(o.runId(), d, o.scheduledFor());     // ON CONFLICT (run_id) DO NOTHING
                fired.add(o.runId());
            }
            schedules.advance(d.id(), nextFire.after(d));             // cron + time zone + DST rule
        }
        return fired;
    }
}
