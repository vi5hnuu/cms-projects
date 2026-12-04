package com.example.crawler.content;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Article 290's SimHash table, reproduced bit for bit by the Java implementation. */
class SimHashTest {
    static final String RECIPE = "Rye sourdough needs a lively starter, so feed it twice the day before you bake. Mix four hundred grams "
        + "of whole rye flour with three hundred and twenty grams of warm water and the starter, then add salt. "
        + "The dough is sticky and will not form a smooth ball like wheat dough, which is normal. Press it into a "
        + "greased tin, smooth the top with a wet spatula and dust it with flour. Leave it covered in a warm place "
        + "until cracks appear across the surface, usually three to five hours. Bake at two hundred and thirty "
        + "degrees for fifteen minutes, then lower the oven to two hundred degrees for another forty five minutes. "
        + "Let the loaf rest a full day before slicing, because the crumb keeps setting as it cools. Rye flour "
        + "holds more water than wheat flour and has little gluten, so the structure comes from starches and from "
        + "the acidity of the starter, which stops enzymes from turning the crumb gummy. A longer, cooler rise "
        + "gives a sourer loaf; a warmer one gives a milder taste and a faster bake day. If the top tears in one "
        + "big crack instead of many small ones, the dough was probably too stiff, so add a little more water next "
        + "time. Keep the loaf wrapped in a cloth rather than plastic, and it will stay moist for most of a week. ";
    static final String FOOTER = "Updated 27 November 2026 at 09:00. Sponsored: kitchen scales on sale.";

    @Test
    void blake2bMatchesTheRfc7693TestVector() {
        assertThat(HexFormat.of().formatHex(Blake2b.hash("abc".getBytes(StandardCharsets.US_ASCII), 64))).isEqualTo(
            "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d1"
                + "7d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923");
    }

    @Test
    void theArticlesTable() {
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("original", RECIPE + FOOTER);
        pages.put("new timestamp", RECIPE + FOOTER.replace("09:00", "12:00"));
        pages.put("copied, new header", "Recipes collected by a link farm, page 4 of 90. " + RECIPE);
        pages.put("edited recipe", RECIPE.replace("four hundred", "five hundred").replace("three to five", "four to six") + FOOTER);
        pages.put("other recipe", "Focaccia is the friendliest bread for beginners because the wet dough does the work. "
            + "Stir flour, water, yeast and salt, leave it overnight in the fridge, then stretch it into an "
            + "oiled pan and dimple it with your fingers. Bake hot until golden and brush with olive oil. " + FOOTER);

        long base = SimHash.of(pages.get("original"));
        StringBuilder table = new StringBuilder();
        pages.forEach((name, text) -> {
            long s = SimHash.of(text);
            int blocks = 0;
            for (int i = 0; i < 4; i++) if (SimHash.block(s, i) == SimHash.block(base, i)) blocks++;
            table.append(String.format("%-19s %016x %3d %d%n", name, s, SimHash.distance(base, s), blocks));
        });
        assertThat(table.toString()).isEqualTo("""
            original            9fc5ebc01f29cd7f   0 4
            new timestamp       1dc5ebc01d29cd7f   3 2
            copied, new header  9fedea801d29cd7d   6 0
            edited recipe       9dc569c019a9cd76   8 0
            other recipe        cc8dc0f512349364  30 0
            """);
    }

    @Test
    void parserTakesTheMainTextSoNavigationDoesNotCount() {
        String html = "<html><body><nav><a href=\"/\">Home</a></nav><main><p>" + RECIPE + "</p><p>" + FOOTER
            + "</p></main></body></html>";
        PageParser.Page page = PageParser.html(html.getBytes(StandardCharsets.UTF_8), "http://blog.example.org/posts/sourdough");
        assertThat(SimHash.of(page.text())).isEqualTo(SimHash.of(RECIPE + FOOTER));
        assertThat(page.links()).containsExactly("/");
        assertThat(page.nofollow()).isFalse();
    }
}
