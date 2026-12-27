package dev.dispatch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/** Small versioned REST API. Binds loopback by default, intended for local learning. */
public final class DispatchServer implements AutoCloseable {
    private static final int BODY_LIMIT = 4096;
    private final HttpServer server;
    private final ExecutorService workers;
    private final Orders orders;

    public DispatchServer(InetSocketAddress address) throws IOException {
        orders = new Orders(Clock.systemUTC(), UUID::randomUUID);
        server = HttpServer.create(address, 32);
        workers = Executors.newFixedThreadPool(8);
        server.setExecutor(workers);
        server.createContext("/", this::handle);
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    @Override public void close() {
        server.stop(0);
        workers.shutdownNow();
    }

    public static void main(String[] args) throws IOException {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        var app = new DispatchServer(new InetSocketAddress("127.0.0.1", port));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        app.start();
        System.out.printf("Dispatch API listening on http://127.0.0.1:%d%n", app.port());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            route(exchange);
        } catch (Orders.Failure failure) {
            respond(exchange, failure.problem.status(), Json.error(failure.problem));
        } catch (RuntimeException unexpected) {
            System.err.println("Unexpected request failure: " + unexpected.getClass().getSimpleName());
            var problem = new Orders.Problem(500, "INTERNAL_ERROR", "Unexpected server error.");
            respond(exchange, 500, Json.error(problem));
        } finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String verb = exchange.getRequestMethod();
        if ("/health".equals(path)) {
            allow(exchange, verb, "GET");
            respond(exchange, 200, "{\"status\":\"ok\"}");
            return;
        }

        String root = "/api/v1/orders";
        if (root.equals(path)) {
            allow(exchange, verb, "GET", "POST");
            if ("GET".equals(verb)) {
                var status = extractStatus(exchange.getRequestURI().getRawQuery());
                String json = orders.list(status).stream().map(Json::order).collect(Collectors.joining(",", "[", "]"));
                respond(exchange, 200, json);
            } else {
                var data = body(exchange, Set.of("reference", "destination"));
                var created = orders.create(data.get("reference"), data.get("destination"));
                exchange.getResponseHeaders().set("Location", root + "/" + created.id());
                respond(exchange, 201, Json.order(created));
            }
            return;
        }
        if (!path.startsWith(root + "/")) throw notFound();
        String[] parts = path.substring(root.length() + 1).split("/", -1);
        if (parts.length < 1 || parts.length > 2 || parts[0].isEmpty()) throw notFound();
        UUID id;
        try {
            id = UUID.fromString(parts[0]);
            if (!id.toString().equalsIgnoreCase(parts[0])) throw new IllegalArgumentException();
        } catch (IllegalArgumentException error) {
            throw new Orders.Failure(400, "INVALID_ID", "Expected a UUID.");
        }
        if (parts.length == 1) {
            allow(exchange, verb, "GET");
            respond(exchange, 200, Json.order(orders.find(id)));
            return;
        }
        if (!Set.of("dispatch", "deliver", "cancel").contains(parts[1])) throw notFound();
        allow(exchange, verb, "POST");
        var order = switch (parts[1]) {
            case "dispatch" -> orders.dispatch(id, body(exchange, Set.of("driver")).get("driver"));
            case "deliver" -> { requireEmptyBody(exchange); yield orders.deliver(id); }
            case "cancel" -> { requireEmptyBody(exchange); yield orders.cancel(id); }
            default -> throw notFound();
        };
        respond(exchange, 200, Json.order(order));
    }

    private static void allow(HttpExchange exchange, String actual, String... allowed) {
        if (!List.of(allowed).contains(actual)) {
            exchange.getResponseHeaders().set("Allow", String.join(", ", allowed));
            throw new Orders.Failure(405, "METHOD_NOT_ALLOWED", "Unsupported method for this endpoint.");
        }
    }

    private static Orders.Failure notFound() {
        return new Orders.Failure(404, "NOT_FOUND", "Endpoint not found.");
    }

    private static Orders.Status extractStatus(String query) {
        if (query == null || query.isEmpty()) return null;
        if (!query.startsWith("status=") || query.contains("&")) {
            throw new Orders.Failure(400, "INVALID_QUERY", "Only a single status filter is supported.");
        }
        try {
            return Orders.Status.valueOf(URLDecoder.decode(query.substring(7), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException error) {
            throw new Orders.Failure(400, "INVALID_QUERY", "Unknown order status.");
        }
    }

    private static void requireEmptyBody(HttpExchange exchange) throws IOException {
        if (exchange.getRequestBody().read() != -1) {
            throw new Orders.Failure(400, "UNEXPECTED_BODY", "This action expects an empty body.");
        }
    }

    private static Map<String, String> body(HttpExchange exchange, Set<String> fields) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw new Orders.Failure(415, "UNSUPPORTED_MEDIA_TYPE", "Expected application/json.");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(BODY_LIMIT + 1);
        if (bytes.length > BODY_LIMIT) {
            throw new Orders.Failure(413, "BODY_TOO_LARGE", "Request body exceeds 4096 bytes.");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw new Orders.Failure(400, "INVALID_ENCODING", "Request must be valid UTF-8.");
        }
        var data = Json.parseObject(text);
        if (!data.keySet().equals(fields)) {
            throw new Orders.Failure(400, "INVALID_FIELDS",
                "Expected exactly these fields: " + String.join(", ", new TreeSet<>(fields)) + ".");
        }
        return data;
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
    }
}
