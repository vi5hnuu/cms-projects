// Many concurrent clients sharing one API key, spread over several instances of the service.
// Run it with docker compose (see README):  java LoadTest.java <path> <api key> <requests> <url>...
// Prints how many requests each instance served and refused, and how many it let through unchecked.
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LoadTest {
    static final int CLIENTS = 32;

    public static void main(String[] args) throws Exception {
        String path = args[0], key = args[1];
        int requests = Integer.parseInt(args[2]);
        List<String> urls = List.of(args).subList(3, args.length);
        HttpClient http = HttpClient.newHttpClient();
        Map<String, Map<Integer, Integer>> statuses = new ConcurrentHashMap<>();
        AtomicInteger next = new AtomicInteger();
        long start = System.nanoTime();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int c = 0; c < CLIENTS; c++) {
                pool.submit(() -> {
                    for (int i; (i = next.getAndIncrement()) < requests; ) {
                        String url = urls.get(i % urls.size());          // round robin, like a load balancer
                        HttpRequest req = HttpRequest.newBuilder(URI.create(url + path))
                                .header("Authorization", "Bearer " + key)
                                .POST(HttpRequest.BodyPublishers.noBody()).build();
                        int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
                        statuses.computeIfAbsent(url, u -> new ConcurrentHashMap<>()).merge(status, 1, Integer::sum);
                    }
                    return null;
                });
            }
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("%d requests to %s with key %s from %d concurrent clients in %d ms%n",
                requests, path, key, CLIENTS, ms);
        int served = 0;
        for (String url : urls) {
            Map<Integer, Integer> s = new TreeMap<>(statuses.getOrDefault(url, Map.of()));
            served += s.getOrDefault(200, 0);
            System.out.printf("  %-18s served %4d  refused (429) %4d  other %s  fail-open so far %s%n", url,
                    s.getOrDefault(200, 0), s.getOrDefault(429, 0), other(s), failOpen(http, url));
        }
        System.out.printf("  total served: %d%n", served);
    }

    static Map<Integer, Integer> other(Map<Integer, Integer> s) {
        Map<Integer, Integer> o = new TreeMap<>(s);
        o.remove(200);
        o.remove(429);
        return o;
    }

    /** The instance's ratelimit.fail_open counter: requests let through because Redis didn't answer. */
    static String failOpen(HttpClient http, String url) throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(url + "/actuator/metrics/ratelimit.fail_open")).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 404) return "0";                         // never incremented yet
        Matcher m = Pattern.compile("\"value\":([0-9.]+)").matcher(r.body());
        return m.find() ? String.valueOf((long) Double.parseDouble(m.group(1))) : "?";
    }
}
