# Interview walkthrough

These are prompts for learning and discussion, not a claim that the portfolio owner built this implementation without AI help.

## 60-second explanation

1. The service models a delivery order from creation to dispatch and completion.
2. `Orders` contains business rules, and `DispatchServer` handles transport concerns.
3. The operations use immutable records and atomic synchronized blocks. A duplicate reference is rejected, not overwritten.
4. The test runner exercises both deterministic domain logic and real HTTP requests, including a concurrency case.
5. The current storage is in-memory and intentionally local-only. To make this resilient across processes, use a relational database and transaction boundaries.

## Understand it before showing it

| Question | Where to inspect |
| --- | --- |
| Why 409 for duplicate references or invalid transitions? | `Orders.java`, `DispatchServer.java` |
| Why do we inject a clock and an ID supplier into the domain? | `Orders.java`, `DispatchTest.java` |
| Why are records immutable? What problem does synchronization solve? | `Orders.java` |
| What happens if two workers create the same reference? | The concurrent request check in `DispatchTest.java` |
| Why return a Location header with 201? | `DispatchServer.java` |
| Why avoid a custom codec at scale? | `Json.java` (limited parser, not general-purpose) |
| Why will a database constraint still be required? | Synchronized code cannot coordinate independent instances. |

## Hands-on changes to make next

- Add a read-only `GET /api/v1/orders/{id}/history` endpoint with transition events and timestamps.
- Define a repository interface and replace the in-memory store with PostgreSQL.
- Change the dispatch command to reject duplicate driver assignments if that is a product requirement; write a failing test before implementing it.
- Implement request pagination and document the ordering.
- Add an integration test for invalid UTF-8 and improve coverage.

Run the tests after each change and make commits that reflect the actual changes. Explain what was generated with AI, what you reviewed and tested, and what you personally changed.
