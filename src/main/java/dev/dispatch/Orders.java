package dev.dispatch;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

/** Atomic operations on immutable order records. The storage is intentionally in-memory. */
final class Orders {
    enum Status { PENDING, DISPATCHED, DELIVERED, CANCELLED }

    record Order(UUID id, String reference, String destination, Status status, String driver,
                 Instant createdAt, Instant updatedAt) { }
    record Problem(int status, String code, String message) { }
    static final class Failure extends RuntimeException {
        final Problem problem;
        Failure(int status, String code, String message) {
            super(message);
            this.problem = new Problem(status, code, message);
        }
    }

    private final Map<UUID, Order> orders = new LinkedHashMap<>();
    private final Set<String> references = new HashSet<>();
    private final Clock clock;
    private final Supplier<UUID> ids;

    Orders(Clock clock, Supplier<UUID> ids) {
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
    }

    synchronized Order create(String reference, String destination) {
        reference = validate(reference, "reference", 64);
        destination = validate(destination, "destination", 200);
        if (references.contains(reference)) {
            throw new Failure(409, "REFERENCE_EXISTS", "An order with this reference already exists.");
        }
        var now = clock.instant();
        var id = ids.get();
        if (orders.containsKey(id)) throw new IllegalStateException("Duplicate generated ID");
        var order = new Order(id, reference, destination, Status.PENDING, null, now, now);
        orders.put(id, order);
        references.add(reference);
        return order;
    }

    synchronized List<Order> list(Status status) {
        return orders.values().stream().filter(o -> status == null || o.status() == status).toList();
    }

    synchronized Order find(UUID id) {
        var order = orders.get(id);
        if (order == null) throw new Failure(404, "ORDER_NOT_FOUND", "Order not found.");
        return order;
    }

    synchronized Order dispatch(UUID id, String driver) {
        return transition(id, Status.PENDING, Status.DISPATCHED, validate(driver, "driver", 64));
    }

    synchronized Order deliver(UUID id) {
        return transition(id, Status.DISPATCHED, Status.DELIVERED, null);
    }

    synchronized Order cancel(UUID id) {
        return transition(id, Status.PENDING, Status.CANCELLED, null);
    }

    private Order transition(UUID id, Status expected, Status target, String newDriver) {
        var old = find(id);
        if (old.status() != expected) {
            throw new Failure(409, "INVALID_TRANSITION",
                "Cannot change " + old.status() + " to " + target + ".");
        }
        var next = new Order(old.id(), old.reference(), old.destination(), target,
            newDriver == null ? old.driver() : newDriver, old.createdAt(), clock.instant());
        orders.put(id, next);
        return next;
    }

    private static String validate(String value, String name, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new Failure(400, "INVALID_FIELD",
                name + " must be non-blank, at most " + max + " characters, and free of control characters.");
        }
        return value.strip();
    }
}
