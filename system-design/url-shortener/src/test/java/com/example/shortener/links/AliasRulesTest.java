package com.example.shortener.links;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AliasRulesTest {
    private final AliasRules rules = new AliasRules();

    @ParameterizedTest
    @ValueSource(strings = {"spring-menu", "sale_2027", "abcd", "Spring-Menu", "a-very-long-alias-of-30-chars0"})
    void allows(String alias) {
        assertThat(rules.requireAllowed(alias)).isEqualTo(alias);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "abc",                               // too short
        "a-very-long-alias-of-31-chars00",   // too long
        "spring menu", "spring.menu", "späti", // characters outside [A-Za-z0-9_-]
        "sale2027", "xK3m9Qa2",              // exactly 8 letters and digits: the generated-code shape
        "help", "API", "Login"               // reserved, in any case
    })
    void refuses(String alias) {
        assertThatThrownBy(() -> rules.requireAllowed(alias))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).status().value()).isEqualTo(400);
    }
}
