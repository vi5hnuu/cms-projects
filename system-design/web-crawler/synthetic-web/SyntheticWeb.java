// A small synthetic web for the crawler to crawl offline: eight fake hosts served by one JDK HttpServer,
// picked by the Host header (in Docker Compose every host name is a network alias of this container).
//
//   port 80    the sites (also works as a plain HTTP proxy target: absolute-form request lines are accepted)
//   port 8081  inspection: GET /log (every request seen), POST /reset, POST /bump?host=..&path=..[&lastmod=..] (change a page)
//
// Run with the JDK's source launcher, no build step: java SyntheticWeb.java
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

public class SyntheticWeb {

    // The recipe texts of article 290's SimHash example, so the crawler's near-duplicate numbers match the article.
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
    static final String FOCACCIA = "Focaccia is the friendliest bread for beginners because the wet dough does the work. "
        + "Stir flour, water, yeast and salt, leave it overnight in the fridge, then stretch it into an "
        + "oiled pan and dimple it with your fingers. Bake hot until golden and brush with olive oil. ";

    static final String NEWS_ROBOTS = """
        User-agent: *
        Disallow: /private/
        Crawl-delay: 3

        Sitemap: http://news.example.com/sitemap.xml
        """;
    // Article 290's robots.txt for blog.example.org, unchanged except for the scheme of the sitemap.
    static final String BLOG_ROBOTS = """
        # robots.txt for blog.example.org
        User-agent: *
        Disallow: /drafts/
        Allow: /drafts/published-
        Disallow: /*?sessionid=

        User-agent: ExampleCrawler
        User-agent: OtherBot
        Disallow: /search
        Disallow: /tag/
        Allow: /tag/bread$
        Disallow: /*.pdf$

        Sitemap: http://blog.example.org/sitemap.xml
        """;

    record Response(int status, Map<String, String> headers, byte[] body, long delayMs) {
        static Response html(String title, String body) {
            String page = "<!doctype html><html><head><title>" + title + "</title></head><body>" + body + "</body></html>";
            return new Response(200, Map.of("Content-Type", "text/html; charset=utf-8"), page.getBytes(StandardCharsets.UTF_8), 0);
        }
        static Response text(int status, String type, String body) {
            return new Response(status, Map.of("Content-Type", type), body.getBytes(StandardCharsets.UTF_8), 0);
        }
        static Response redirect(int status, String location) {
            return new Response(status, Map.of("Location", location), new byte[0], 0);
        }
        static Response status(int status) {
            return text(status, "text/html; charset=utf-8", "<!doctype html><title>" + status + "</title>");
        }
        Response slow(long ms) {
            return new Response(status, headers, body, ms);
        }
        Response with(String header, String value) {
            Map<String, String> h = new LinkedHashMap<>(headers);
            h.put(header, value);
            return new Response(status, h, body, delayMs);
        }
    }

    /** One request as the site saw it; times in microseconds since the server started. */
    record Hit(long seq, String host, String target, int status, long startMicros, long endMicros,
               int inFlightOnHost, String ifNoneMatch, String userAgent) {
        String line() {
            return seq + "\t" + host + "\t" + target + "\t" + status + "\t" + startMicros + "\t" + endMicros + "\t"
                + inFlightOnHost + "\t" + (ifNoneMatch == null ? "-" : ifNoneMatch) + "\t" + userAgent;
        }
    }

    static final long T0 = System.nanoTime();
    static final AtomicLong SEQ = new AtomicLong();
    static final List<Hit> LOG = new ArrayList<>();
    static final Map<String, AtomicInteger> IN_FLIGHT = new ConcurrentHashMap<>();
    static final Map<String, Integer> VERSIONS = new ConcurrentHashMap<>();   // "host path" -> content version
    static final Map<String, String> LASTMOD = new ConcurrentHashMap<>();     // "host path" -> lastmod set by /bump
    static final Instant BASE_TIME = Instant.parse("2026-11-26T18:00:00Z");
    static final byte[] GZIP_BOMB = gzipBomb(20 * 1024 * 1024);              // ~20 KB that inflate to 20 MB

    public static void main(String[] args) throws IOException {
        HttpServer sites = HttpServer.create(new InetSocketAddress(80), 200);
        sites.createContext("/", SyntheticWeb::serve);
        sites.setExecutor(Executors.newVirtualThreadPerTaskExecutor());   // a slow host must not hold up the others
        sites.start();

        HttpServer admin = HttpServer.create(new InetSocketAddress(8081), 50);
        admin.createContext("/", SyntheticWeb::admin);
        admin.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        admin.start();
        System.out.println("synthetic web up: sites on :80, inspection on :8081");
    }

    static void serve(HttpExchange ex) throws IOException {
        URI uri = ex.getRequestURI();
        String host = uri.getHost() != null ? uri.getHost() : ex.getRequestHeaders().getFirst("Host");
        host = host == null ? "" : host.toLowerCase().replaceFirst(":\\d+$", "");
        String path = uri.getRawPath();
        String query = uri.getRawQuery();
        String target = path + (query == null ? "" : "?" + query);
        String ifNoneMatch = ex.getRequestHeaders().getFirst("If-None-Match");

        AtomicInteger counter = IN_FLIGHT.computeIfAbsent(host, h -> new AtomicInteger());
        int inFlight = counter.incrementAndGet();
        long start = micros();
        int status = 500;
        try {
            Response r = route(host, path, query == null ? "" : query, ifNoneMatch);
            status = r.status();
            if (r.delayMs() > 0) Thread.sleep(r.delayMs());
            r.headers().forEach((k, v) -> ex.getResponseHeaders().set(k, v));
            boolean noBody = r.body().length == 0 || r.status() == 304 || "HEAD".equals(ex.getRequestMethod());
            ex.sendResponseHeaders(r.status(), noBody ? -1 : r.body().length);
            if (!noBody) {
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(r.body());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            // the client gave up (a size cap or timeout); still logged below
        } finally {
            ex.close();
            counter.decrementAndGet();
            synchronized (LOG) {
                LOG.add(new Hit(SEQ.incrementAndGet(), host, target, status, start, micros(), inFlight, ifNoneMatch,
                    String.valueOf(ex.getRequestHeaders().getFirst("User-Agent"))));
            }
        }
    }

    static Response route(String host, String path, String query, String ifNoneMatch) {
        return switch (host) {
            case "news.example.com" -> news(path, ifNoneMatch);
            case "blog.example.org" -> blog(path, query);
            case "mirror.example.org" -> mirror(path);
            case "docs.example.com" -> docs(path);
            case "shop.example.net" -> path.equals("/robots.txt")
                ? Response.status(503)                                   // robots.txt unreachable: crawl nothing
                : Response.html("Deals", "<main><p>Winter deals.</p></main>");
            case "calendar.example.org" -> calendar(path, query);
            case "slow.example.net" -> slow(path);
            default -> Response.status(404);
        };
    }

    // ---- news.example.com: robots rules with Crawl-delay, a sitemap, a page with an ETag, many spellings of one URL
    static Response news(String path, String ifNoneMatch) {
        return switch (path) {
            case "/robots.txt" -> Response.text(200, "text/plain", NEWS_ROBOTS);
            case "/" -> Response.html("News", """
                <nav><a href="/">Home</a></nav><main><p>Top stories.</p>
                <a href="/world/storm-update">Storm update</a>
                <a href="/world/storm-update?utm_source=feed#comments">Storm update (feed)</a>
                <a href="/world/../world/%73torm-update">Storm update (odd spelling)</a>
                <a href="HTTP://News.Example.com:80/world/storm-update#top">Storm update (shouting)</a>
                <a href="world/storm-update?sessionid=8f3a">Storm update (session)</a>
                <a href="/archive/2019/05">Archive</a>
                <a href="/private/staff-notes">Staff only</a>
                <a href="/old-world">Old world section</a>
                <a href="/gone">Removed story</a>
                <a href="/missing">Broken link</a>
                <a href="/photos/storm.jpg">Photo</a>
                <a href="mailto:desk@news.example.com">Mail us</a>
                <a href="javascript:void(0)">Share</a>
                <a href="http://blog.example.org/">Food blog</a>
                <a href="http://docs.example.com/">Docs</a>
                <a href="http://shop.example.net/deals">Deals</a>
                <a href="http://calendar.example.org/events?month=2026-12">Events</a>
                <a href="http://slow.example.net/">A slow site</a>
                </main>""");
            case "/world/storm-update" -> {
                int v = version("news.example.com", path);
                String etag = "\"storm-v" + v + "\"";
                if (etag.equals(ifNoneMatch)) {                          // conditional GET: nothing changed
                    yield new Response(304, Map.of("ETag", etag), new byte[0], 0);
                }
                yield Response.html("Storm update", "<main><p>Storm update number " + v + ". The storm moved east overnight; "
                        + "ferries are running again and power is back in most districts.</p><a href=\"/\">Home</a></main>")
                    .with("ETag", etag)
                    .with("Last-Modified", httpDate(lastModified(v)));
            }
            case "/world/markets" -> Response.html("Markets", "<main><p>Markets were calm today.</p></main>");
            case "/archive/2019/05" -> Response.html("Archive", "<main><p>Stories from May 2019.</p></main>");
            case "/world/moved-here" -> Response.html("World", "<main><p>The world section moved here.</p></main>");
            case "/private/staff-notes" -> Response.html("Staff", "<main><p>Never crawl this.</p></main>");
            case "/old-world" -> Response.redirect(301, "/world/moved-here");
            case "/gone" -> Response.status(410);
            case "/sitemap.xml" -> Response.text(200, "application/xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>http://news.example.com/</loc></url>
                  <url><loc>http://news.example.com/world/storm-update</loc><lastmod>%s</lastmod></url>
                  <url><loc>http://news.example.com/world/markets</loc></url>
                </urlset>
                """.formatted(lastModified(version("news.example.com", "/world/storm-update"))));
            default -> Response.status(404);
        };
    }

    // ---- blog.example.org: article 290's robots.txt; the sourdough post of the SimHash example
    static Response blog(String path, String query) {
        return switch (path) {
            case "/robots.txt" -> Response.text(200, "text/plain", BLOG_ROBOTS);
            case "/" -> Response.html("Blog", """
                <main><p>A blog about bread.</p>
                <a href="/posts/sourdough">Sourdough</a>
                <a href="/posts/sourdough?sessionid=a81c">Sourdough again</a>
                <a href="/posts/focaccia">Focaccia</a>
                <a href="/tag/bread">Bread</a>
                <a href="/tag/bread?page=2">Bread, page 2</a>
                <a href="/search?q=rye">Search rye</a>
                <a href="/drafts/new-post">Draft</a>
                <a href="/files/menu.pdf">Menu</a>
                </main>""");
            case "/posts/sourdough" -> Response.html("Rye sourdough",
                "<nav><a href=\"/\">Home</a> <a href=\"/about\">About</a> <a href=\"http://mirror.example.org/\">Mirrors</a></nav>"
                    + "<main><p>" + RECIPE + "</p><p>" + FOOTER + "</p></main>");
            case "/posts/focaccia" -> Response.html("Focaccia", "<main><p>" + FOCACCIA + "</p><p>" + FOOTER + "</p></main>");
            case "/tag/bread" -> query.isEmpty()
                ? Response.html("Bread", "<main><a href=\"/posts/sourdough\">Sourdough</a> <a href=\"/tag/bread?page=2\">Next</a></main>")
                : Response.html("Bread", "<main><p>Older bread posts.</p></main>");
            case "/about" -> Response.html("About", "<main><p>Who bakes here.</p></main>");
            case "/drafts/new-post" -> Response.html("Draft", "<main><p>A draft our crawler may read; other bots may not.</p></main>");
            case "/search" -> Response.html("Search", "<main><p>Results.</p></main>");
            case "/files/menu.pdf" -> Response.text(200, "application/pdf", "%PDF-1.7");
            case "/sitemap.xml" -> Response.text(200, "application/xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>http://blog.example.org/posts/sourdough</loc></url>
                  <url><loc>http://blog.example.org/posts/focaccia</loc></url>
                </urlset>
                """);
            default -> Response.status(404);
        };
    }

    // ---- mirror.example.org: no robots.txt (404 = no rules); an exact copy and near copies of the sourdough post
    static Response mirror(String path) {
        return switch (path) {
            case "/" -> Response.html("Mirror", """
                <main><a href="/copy/sourdough">Copy</a> <a href="/copy/sourdough-new-time">Copy, new time</a>
                <a href="/copy/sourdough-farm">Copy with a header</a></main>""");
            case "/copy/sourdough" -> blog("/posts/sourdough", "");           // byte for byte the blog's page
            case "/copy/sourdough-new-time" -> Response.html("Rye sourdough",
                "<main><p>" + RECIPE + "</p><p>" + FOOTER.replace("09:00", "12:00") + "</p></main>");
            case "/copy/sourdough-farm" -> Response.html("Rye sourdough",
                "<main><p>Recipes collected by a link farm, page 4 of 90. " + RECIPE + "</p></main>");
            default -> Response.status(404);
        };
    }

    // ---- docs.example.com: no robots.txt; redirects (same host, cross host, endless), a compression bomb, a path loop
    static Response docs(String path) {
        if (path.startsWith("/hop/")) {                                 // /hop/1 -> /hop/2 -> ... forever
            int n = Integer.parseInt(path.substring(5));
            return Response.redirect(301, "/hop/" + (n + 1));
        }
        if (path.startsWith("/loop/")) {                                // a relative link that adds a/b/ each time
            return Response.html("Loop", "<main><p>Section " + path + "</p><a href=\"a/b/\">Deeper</a></main>");
        }
        return switch (path) {
            case "/" -> Response.html("Docs", """
                <main><a href="/guide">Guide</a> <a href="/to-blog">Recipes</a> <a href="/huge">Big file</a>
                <a href="/loop/">Loop</a> <a href="/hop/1">Hops</a></main>""");
            case "/guide" -> Response.redirect(301, "/guide/install");
            case "/guide/install" -> Response.html("Install", "<main><p>Install the tool.</p></main>");
            case "/to-blog" -> Response.redirect(302, "http://blog.example.org/posts/focaccia");
            case "/huge" -> new Response(200, Map.of("Content-Type", "text/html", "Content-Encoding", "gzip"), GZIP_BOMB, 0);
            default -> Response.status(404);
        };
    }

    // ---- calendar.example.org: a crawl trap, every month links to the next one, forever
    static Response calendar(String path, String query) {
        if (!path.equals("/events")) return Response.status(404);
        String month = query.startsWith("month=") ? query.substring(6) : "2026-12";
        int y = Integer.parseInt(month.substring(0, 4));
        int m = Integer.parseInt(month.substring(5, 7));
        String next = m == 12 ? (y + 1) + "-01" : y + "-" + String.format("%02d", m + 1);
        return Response.html("Events " + month, "<main><p>No events in " + month + ".</p>"
            + "<a href=\"/events?month=" + next + "\">Next month</a></main>");
    }

    // ---- slow.example.net: every answer takes 1.2 s; /busy answers 503 with Retry-After
    static Response slow(String path) {
        return switch (path) {
            case "/" -> Response.html("Slow", "<main><a href=\"/p1\">1</a> <a href=\"/p2\">2</a> <a href=\"/busy\">busy</a></main>").slow(1200);
            case "/p1", "/p2" -> Response.html("Slow page", "<main><p>Slow page " + path + ".</p></main>").slow(1200);
            case "/busy" -> Response.status(503).with("Retry-After", "120");
            default -> Response.status(404);
        };
    }

    // ---- inspection port
    static void admin(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String body = "ok\n";
        switch (path) {
            case "/log" -> {
                StringBuilder sb = new StringBuilder();
                synchronized (LOG) {
                    LOG.forEach(h -> sb.append(h.line()).append('\n'));
                }
                body = sb.toString();
            }
            case "/reset" -> {
                synchronized (LOG) {
                    LOG.clear();
                }
                VERSIONS.clear();
                LASTMOD.clear();
            }
            case "/bump" -> {
                Map<String, String> q = new LinkedHashMap<>();
                for (String kv : ex.getRequestURI().getQuery().split("&")) {
                    String[] p = kv.split("=", 2);
                    q.put(p[0], p[1]);
                }
                VERSIONS.merge(q.get("host") + " " + q.get("path"), 1, Integer::sum);
                if (q.containsKey("lastmod")) LASTMOD.put(q.get("host") + " " + q.get("path"), q.get("lastmod"));
                body = "version " + version(q.get("host"), q.get("path")) + "\n";
            }
            case "/health" -> body = "UP\n";
            default -> body = "unknown\n";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    static int version(String host, String path) {
        return VERSIONS.getOrDefault(host + " " + path, 0) + 1;
    }

    static String lastModified(int version) {
        String set = LASTMOD.get("news.example.com /world/storm-update");
        if (set != null && version > 1) return set;
        return BASE_TIME.plusSeconds(3600L * version).toString();
    }

    static String httpDate(String iso) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.parse(iso).atOffset(ZoneOffset.UTC));
    }

    static long micros() {
        return (System.nanoTime() - T0) / 1000;
    }

    static byte[] gzipBomb(int size) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                byte[] line = "<p>zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz</p>\n".getBytes(StandardCharsets.US_ASCII);
                for (int written = 0; written < size; written += line.length) gz.write(line);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
