package com.example.notify;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Renders at send time, so a template fix reaches messages still in a lane. The locale falls back
 * de-AT -> de -> en (article 294, deep dive 7). The accept API already checked the variables.
 */
@Component
public class Templates {
    private final Map<String, Map<String, Map<String, String>>> templates;

    Templates(NotifyProperties props) {
        this.templates = props.templates();
    }

    public Rendered render(Delivery d) {
        Map<String, String> byLocale = templates.get(d.type()).get(d.channel());
        for (String locale : fallbackChain(d.locale())) {
            String template = byLocale.get(locale);
            if (template != null) return new Rendered(locale, fill(template, d.data()));
        }
        throw new IllegalStateException("no template for " + d.type() + "/" + d.channel());
    }

    static List<String> fallbackChain(String locale) {
        List<String> chain = new ArrayList<>(List.of(locale));
        if (locale.contains("-")) chain.add(locale.substring(0, locale.indexOf('-')));
        if (!chain.contains("en")) chain.add("en");
        return chain;
    }

    static String fill(String template, Map<String, Object> data) {
        String out = template;
        for (var e : data.entrySet()) out = out.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
        return out;
    }
}
