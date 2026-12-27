package dev.dispatch;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class DispatchTest {
    private static int checks;
    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3)).build();
    private static String base;

    public static void main(String[] args) throws Exception {
        domainTests();
        try (var server = new DispatchServer(new InetSocketAddress("127.0.0.1", 0))) {
            server.start();
            base = "http://127.0.0.1:" + server.port();
            httpTests();
        }
        System.out.println("PASS — " + checks + " assertions (domain + real HTTP integration)");
    }

    private static void domainTests() {
        var id = UUID.fromString("d5b02dea-ee90-42b5-a30f-65d886a8418a");
        var now = Instant.parse("2026-01-01T00:00:00Z");
        var orders = new Orders(Clock.fixed(now, ZoneOffset.UTC), () -> id);
        var created = orders.create(" REF-1 ", "Central depot");
        check(created.reference().equals("REF-1"), "normalization");
        check(created.id().equals(id), "dependency-injected ID");
        check(created.createdAt().equals(now), "dependency-injected clock");
        check(created.status() == Orders.Status.PENDING, "initial status");
        var dispatched = orders.dispatch(id, "D-01");
        check(dispatched.status() == Orders.Status.DISPATCHED, "dispatch");
        check(dispatched.driver().equals("D-01"), "driver assigned");
        var delivered = orders.deliver(id);
        check(delivered.status() == Orders.Status.DELIVERED, "deliver");
        check(delivered.driver().equals("D-01"), "driver retained");
        try {
            orders.cancel(id);
            throw new AssertionError("terminal order should not be cancellable");
        } catch (Orders.Failure failure) {
            check(failure.problem.status() == 409, "state conflict");
        }
    }

    private static void httpTests() throws Exception {
        expect(get("/health"), 200, "\"status\":\"ok\"");
        var created = post("/api/v1/orders", "{\"reference\":\"ORDER-101\",\"destination\":\"Astana – Bay \\\"A\\\"\"}");
        expect(created, 201, "\"status\":\"PENDING\"");
        check(created.body().contains("Bay \\\"A\\\""), "JSON output escaping");
        String location = created.headers().firstValue("Location").orElseThrow();
        check(location.startsWith("/api/v1/orders/"), "Location header");
        expect(get(location), 200, "\"reference\":\"ORDER-101\"");
        expect(get("/api/v1/orders?status=PENDING"), 200, "ORDER-101");
        expect(get("/api/v1/orders?status=DELIVERED"), 200, "[]");
        expect(post("/api/v1/orders", "{\"reference\":\"ORDER-101\",\"destination\":\"Depot\"}"),
            409, "REFERENCE_EXISTS");
        expect(post(location + "/deliver", null), 409, "INVALID_TRANSITION");
        expect(post(location + "/dispatch", "{\"driver\":\"DRIVER-4\"}"), 200, "\"status\":\"DISPATCHED\"");
        expect(post(location + "/dispatch", "{\"driver\":\"DRIVER-5\"}"), 409, "INVALID_TRANSITION");
        expect(post(location + "/deliver", null), 200, "\"status\":\"DELIVERED\"");
        expect(get("/api/v1/orders?status=PENDING"), 200, "[]");
        expect(get("/api/v1/orders?status=DELIVERED"), 200, "DRIVER-4");
        expect(post(location + "/cancel", null), 409, "INVALID_TRANSITION");

        var second = post("/api/v1/orders", "{\"reference\":\"ORDER-102\",\"destination\":\"Depot\"}");
        var secondPath = second.headers().firstValue("Location").orElseThrow();
        expect(post(secondPath + "/cancel", null), 200, "\"status\":\"CANCELLED\"");

        expect(get("/api/v1/orders/not-a-uuid"), 400, "INVALID_ID");
        expect(get("/api/v1/orders/00000000-0000-0000-0000-000000000000"), 404, "ORDER_NOT_FOUND");
        expect(get("/api/v1/orders?status=UNKNOWN"), 400, "INVALID_QUERY");
        expect(get("/api/v1/orders?other=1"), 400, "INVALID_QUERY");
        expect(post("/api/v1/orders", "{\"reference\":\"   \",\"destination\":\"Depot\"}"), 400, "INVALID_FIELD");
        expect(post("/api/v1/orders", "{\"reference\":\"A\",\"destination\":7}"), 400, "INVALID_JSON");
        expect(post("/api/v1/orders", "{\"reference\":\"A\",\"destination\":\"Depot\",\"reference\":\"B\"}"),
            400, "INVALID_JSON");
        expect(post("/api/v1/orders", "{\"reference\":\"A\"}"), 400, "INVALID_FIELDS");
        expect(post("/api/v1/orders", "{\"reference\":\"Z\",\"destination\":\"" + "x".repeat(4100) + "\"}"),
            413, "BODY_TOO_LARGE");
        var unsupported = CLIENT.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/orders"))
            .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("bad")).build(),
            HttpResponse.BodyHandlers.ofString());
        expect(unsupported, 415, "UNSUPPORTED_MEDIA_TYPE");
        var method = CLIENT.send(HttpRequest.newBuilder(URI.create(base + location))
            .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        expect(method, 405, "METHOD_NOT_ALLOWED");
        check(method.headers().firstValue("Allow").orElse("").equals("GET"), "Allow header");
        expect(get("/not-found"), 404, "NOT_FOUND");
        expect(post(secondPath + "/cancel", "{}"), 400, "UNEXPECTED_BODY");

        String payload = "{\"reference\":\"RACE-1\",\"destination\":\"Depot\"}";
        var first = CLIENT.sendAsync(request("/api/v1/orders", payload), HttpResponse.BodyHandlers.ofString());
        var race = CLIENT.sendAsync(request("/api/v1/orders", payload), HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(first, race).join();
        int a = first.get().statusCode(), b = race.get().statusCode();
        check((a == 201 && b == 409) || (a == 409 && b == 201), "atomic unique reference");
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest request(String path, String body) {
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3));
        if (body == null) return builder.POST(HttpRequest.BodyPublishers.noBody()).build();
        return builder.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private static HttpResponse<String> post(String path, String body) throws Exception {
        return CLIENT.send(request(path, body), HttpResponse.BodyHandlers.ofString());
    }

    private static void expect(HttpResponse<String> response, int status, String contains) {
        check(response.statusCode() == status, "expected HTTP " + status + " got " + response.statusCode() + " " + response.body());
        check(response.body().contains(contains), "expected " + contains + " in " + response.body());
        check(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"), "content type");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
