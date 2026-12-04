package com.example.shortener.api;

import com.example.shortener.AppProperties;
import com.example.shortener.AppProperties.Account;
import com.example.shortener.links.RateLimitedException;
import com.example.shortener.support.FixedWindowLimiter;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** API keys -> accounts, and each account's creation limit per minute (article 268). */
@Component
public class Accounts {
    private final Map<String, Account> byKey;
    private final FixedWindowLimiter creates;

    public Accounts(AppProperties props, Clock clock) {
        this.byKey = props.accounts().stream().collect(Collectors.toUnmodifiableMap(Account::apiKey, Function.identity()));
        this.creates = new FixedWindowLimiter(clock);
    }

    public Optional<Account> byApiKey(String key) {
        return Optional.ofNullable(byKey.get(key));
    }

    /** One create (a batch counts item by item); 429 with Retry-After when over the limit. */
    public void requireCreateAllowed(Account account) {
        if (!creates.tryAcquire(Long.toString(account.ownerId()), account.createsPerMinute()))
            throw new RateLimitedException(creates.secondsToReset());
    }
}
