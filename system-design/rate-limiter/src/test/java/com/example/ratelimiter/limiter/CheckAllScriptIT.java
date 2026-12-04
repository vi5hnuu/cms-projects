package com.example.ratelimiter.limiter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.RedisSupport;
import com.example.ratelimiter.limiter.LocalLimit.SlidingWindowCounter;
import com.example.ratelimiter.rules.Descriptors;
import com.example.ratelimiter.rules.Rule;
import com.example.ratelimiter.rules.RuleSet;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * check_all.lua on a real Redis (article 271). The script decides with Redis's TIME, so these tests
 * read the same clock and use limits whose results can't depend on how fast the test runs.
 */
@Testcontainers
class CheckAllScriptIT {

    @Container
    static final GenericContainer<?> REDIS = RedisSupport.redis();

    static StringRedisTemplate redis;
    static RedisLimiter limiter;

    // Article 271's lab: a render bucket of 5 per second, burst 20, and the account's daily 10,000.
    static final RuleSet RULES = RuleSet.parse("""
            - {name: renders, match: {}, per: key, token_bucket: {rate_per_s: 5, burst: 20}}
            - {name: lab-renders, match: {}, per: key, token_bucket: {rate_per_s: 0.01, burst: 20}}
            - {name: slow-renders, match: {}, per: key, token_bucket: {rate_per_s: 2, burst: 5}}
            - {name: daily, match: {}, per: account, fixed_window: {limit: 10000, window: day}}
            - {name: uploads, match: {}, per: key, sliding_window: {limit: 100, window_s: 86400}}
            - {name: tiny-window, match: {}, per: key, fixed_window: {limit: 100, window: day}}
            """);

    @BeforeAll
    static void connect() {
        redis = RedisSupport.template(REDIS);
        limiter = new RedisLimiter(redis, Clock.systemUTC());
    }

    static Rule rule(String name) {
        return RULES.rules().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    static Descriptors client(String key, String account) {
        return new Descriptors(Map.of("key", key, "account", account, "ip64", "203.0.113.7"));
    }

    static String key(Descriptors d, String rule) {
        return RedisLimiter.key(d, rule(rule), System.currentTimeMillis());
    }

    @Test
    void sixtyQuickRequestsGetTheBurstAndRefusalsCostNoDailyQuota() {
        // Like the lab, but refilling one token per 100 s, so "20 then nothing" can't depend on speed.
        List<Rule> rules = List.of(rule("lab-renders"), rule("daily"));
        Descriptors d = client("k_7f3a", "acct_2209");
        int served = 0, refused = 0;
        Verdict firstRefusal = null;
        for (int i = 0; i < 60; i++) {
            Verdict v = limiter.checkAll(d, rules);
            if (v.allowed()) served++;
            else {
                refused++;
                if (firstRefusal == null) firstRefusal = v;
            }
        }
        assertThat(served).isEqualTo(20);
        assertThat(refused).isEqualTo(40);
        assertThat(firstRefusal.refusedBy().name()).isEqualTo("lab-renders");
        assertThat(firstRefusal.waitMs()).isBetween(99_000L, 100_000L);   // one interval, minus elapsed ms
        assertThat(redis.opsForValue().get(key(d, "daily"))).isEqualTo("20");
    }

    @Test
    void allOrNothingARefusalByTheSecondLimitDoesNotChargeTheFirst() {
        List<Rule> rules = List.of(rule("renders"), rule("daily"));
        Descriptors d = client("k_aon", "acct_aon");
        assertThat(limiter.checkAll(d, rules).allowed()).isTrue();
        String daily = key(d, "daily"), bucket = key(d, "renders");
        redis.opsForValue().set(daily, "9999", 3600, TimeUnit.SECONDS);

        assertThat(limiter.checkAll(d, rules).allowed()).isTrue();      // uses the day's last unit
        String tatBefore = redis.opsForValue().get(bucket);
        Verdict v = limiter.checkAll(d, rules);
        assertThat(v.allowed()).isFalse();
        assertThat(v.refusedBy().name()).isEqualTo("daily");
        assertThat(v.waitMs()).isBetween(3_590_000L, 3_600_000L);       // the daily key's remaining lifetime
        assertThat(redis.opsForValue().get(bucket)).isEqualTo(tatBefore);   // bucket not charged
        assertThat(redis.opsForValue().get(daily)).isEqualTo("10000");
    }

    @Test
    void gcraAllowsExactlyTheBurstThenTheRate() throws InterruptedException {
        List<Rule> rules = List.of(rule("slow-renders"));               // 2 per second (T = 500 ms), burst 5
        Descriptors d = client("k_rate", "acct_rate");
        int burst = 0;
        Verdict refusal = null;
        for (int i = 0; i < 8; i++) {                                   // 8 calls take a few ms, not 500
            Verdict v = limiter.checkAll(d, rules);
            if (v.allowed()) burst++;
            else if (refusal == null) refusal = v;
        }
        assertThat(burst).isEqualTo(5);
        assertThat(refusal.waitMs()).isBetween(1L, 500L);

        // Then the rate: keep asking every 10 ms for 3 s of Redis time; one more per 500 ms gets in.
        long start = RedisSupport.redisTime(redis);
        long tatAtStart = Long.parseLong(redis.opsForValue().get(key(d, "slow-renders")));
        int admitted = 0;
        while (RedisSupport.redisTime(redis) - start < 3_000) {
            if (limiter.checkAll(d, rules).allowed()) admitted++;
            Thread.sleep(10);
        }
        long end = RedisSupport.redisTime(redis);
        // The bucket admits a request when now >= tat - burst * T, and each admission moves tat by T.
        long expected = Math.floorDiv(end - (tatAtStart - 5 * 500), 500);
        assertThat(admitted).isBetween((int) expected - 1, (int) expected + 1);
        assertThat(admitted).isBetween(5, 7);                            // ~3 s at 2 per second
    }

    @Test
    void fourTenthsOfATokenMeansWait120Ms() {
        // Article 270, practice 3: 5 per second, burst 20, 0.4 tokens left -> wait 0.12 s.
        Descriptors d = client("k_04", "acct_04");
        long now = RedisSupport.redisTime(redis);
        redis.opsForValue().set(key(d, "renders"), String.valueOf(now + 3_920), 10, TimeUnit.SECONDS);   // 19.6 T ahead
        Verdict v = limiter.checkAll(d, List.of(rule("renders")));
        assertThat(v.allowed()).isFalse();
        assertThat(v.waitMs()).isBetween(90L, 120L);                    // 120 minus the ms since we read TIME
    }

    @Test
    void slidingWindowScriptMatchesTheJavaCounter() {
        Descriptors d = client("k_sw", "acct_sw");
        long w = 86_400_000;
        long now = RedisSupport.redisTime(redis);
        long n = now / w, e = now % w;
        // Yesterday's window was busy and today's is empty: the estimate is prev x (W - e) / W, about 150
        // whatever the time of day, so the limit of 100 refuses and the wait comes from the formula.
        int prev = (int) Math.min(1_000_000, 150 * w / (w - e));
        redis.opsForHash().putAll(key(d, "uploads"), Map.of("n", String.valueOf(n - 1), "cur", String.valueOf(prev), "prev", "0"));
        SlidingWindowCounter java = new SlidingWindowCounter(100, w);
        for (int i = 0; i < prev; i++) java.charge((n - 1) * w);
        long expected = java.waitMs(now);

        Verdict v = limiter.checkAll(d, List.of(rule("uploads")));
        assertThat(expected).isPositive();
        assertThat(v.allowed()).isFalse();
        assertThat(v.waitMs()).isBetween(expected - 100, expected);      // same formula, a few ms later
    }

    @Test
    void everyKeyGetsItsExpiryInTheSameStep() {
        Descriptors d = client("k_ttl", "acct_ttl");
        List<Rule> rules = List.of(rule("renders"), rule("daily"), rule("uploads"));
        assertThat(limiter.checkAll(d, rules).allowed()).isTrue();
        for (Rule r : rules) {
            assertThat(redis.getExpire(key(d, r.name()), TimeUnit.MILLISECONDS)).as(r.name()).isPositive();   // never -1 (race 2)
        }
    }

    @Test
    void allowedReplyCarriesWhatIsLeftForTheHeaders() {
        Descriptors d = client("k_left", "acct_left");
        Verdict v = limiter.checkAll(d, List.of(rule("renders"), rule("daily"), rule("uploads")));
        assertThat(v.states()).extracting(Verdict.LimitState::available).containsExactly(19L, 9_999L, 99L);
        assertThat(v.states().get(0).windowMs()).isEqualTo(200);        // bucket full again after one T
    }

    @Test
    void checkThenActOverAdmitsButTheScriptAdmitsExactlyTheLimit() throws Exception {
        // Race 1 from article 271, made deterministic: 8 callers all read the counter at 99 before
        // any of them writes. "In flight minus one" over the limit, exactly.
        int callers = 8;
        redis.opsForValue().set("rl:race", "99");
        CyclicBarrier allRead = new CyclicBarrier(callers);
        AtomicInteger admitted = new AtomicInteger();
        runConcurrently(callers, () -> {
            long n = Long.parseLong(redis.opsForValue().get("rl:race"));   // check...
            allRead.await();
            if (n < 100) {                                                  // ...then act
                redis.opsForValue().increment("rl:race");
                admitted.incrementAndGet();
            }
            return null;
        });
        assertThat(admitted.get()).isEqualTo(8);
        assertThat(redis.opsForValue().get("rl:race")).isEqualTo("107");

        Descriptors d = client("k_race", "acct_race");
        List<Rule> rules = List.of(rule("tiny-window"));
        redis.opsForValue().set(key(d, "tiny-window"), "99", 60, TimeUnit.SECONDS);
        CyclicBarrier together = new CyclicBarrier(callers);
        AtomicInteger viaScript = new AtomicInteger();
        runConcurrently(callers, () -> {
            together.await();
            if (limiter.checkAll(d, rules).allowed()) viaScript.incrementAndGet();
            return null;
        });
        assertThat(viaScript.get()).isEqualTo(1);
        assertThat(redis.opsForValue().get(key(d, "tiny-window"))).isEqualTo("100");
    }

    private static void runConcurrently(int n, java.util.concurrent.Callable<Void> task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            List<Future<Void>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(task));
            for (Future<Void> f : fs) f.get(30, TimeUnit.SECONDS);
        }
    }
}
