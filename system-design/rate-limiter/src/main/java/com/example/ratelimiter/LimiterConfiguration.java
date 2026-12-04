package com.example.ratelimiter;

import com.example.ratelimiter.limiter.Limiter;
import com.example.ratelimiter.limiter.LocalLimiter;
import com.example.ratelimiter.limiter.RedisLimiter;
import com.example.ratelimiter.rules.RuleSet;
import io.lettuce.core.ClientOptions;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
class LimiterConfiguration {

    private static final Logger log = LoggerFactory.getLogger(LimiterConfiguration.class);

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RuleSet ruleSet(RateLimitProperties props) {
        RuleSet rules = RuleSet.load(props.rules());
        log.info("loaded {} rules from {}", rules.rules().size(), props.rules());
        return rules;
    }

    /**
     * While Redis is unreachable, reject commands at once (and fail open) instead of queueing them: the
     * default queue would replay them on reconnect and charge limits for requests already let through.
     */
    @Bean
    LettuceClientConfigurationBuilderCustomizer failFastWhenDisconnected() {
        return builder -> builder.clientOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .build());
    }

    @Bean
    Limiter limiter(RateLimitProperties props, StringRedisTemplate redis, Clock clock) {
        log.info("counter store: {}", props.store());
        return props.store() == RateLimitProperties.Store.LOCAL ? new LocalLimiter(clock) : new RedisLimiter(redis, clock);
    }
}
