package com.example.shortener.links;

import com.example.shortener.codes.Base62;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Custom alias rules from article 286: 4 to 30 letters, digits, '-' and '_'; never exactly
 * 8 letters and digits (that shape is reserved for generated codes, so the two can't clash);
 * no reserved words. Case variants of existing aliases are refused by the database's
 * unique index on lower(code).
 */
@Component
public class AliasRules {
    private static final Pattern SYNTAX = Pattern.compile("[0-9A-Za-z_-]{4,30}");
    private static final Set<String> RESERVED =
            Set.of("api", "login", "logout", "help", "admin", "about", "terms", "privacy", "error", "actuator", "internal", "static");

    public String requireAllowed(String alias) {
        if (!SYNTAX.matcher(alias).matches())
            throw ApiException.badRequest("Alias must be 4 to 30 letters, digits, '-' or '_'");
        if (Base62.isGeneratedShape(alias))
            throw ApiException.badRequest("Alias can't be exactly 8 letters and digits: that shape is reserved for generated codes");
        if (RESERVED.contains(alias.toLowerCase(Locale.ROOT)))
            throw ApiException.badRequest("Alias '" + alias + "' is reserved");
        return alias;
    }
}
