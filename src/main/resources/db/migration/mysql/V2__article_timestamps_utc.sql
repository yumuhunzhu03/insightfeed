-- V2: article timestamps become UTC instants (java.time.Instant).
--
-- On MySQL, Hibernate maps Instant to DATETIME(6) and the JDBC URL pins
-- serverTimezone=UTC, so the column type does not change; what changes
-- is the meaning of the stored values: from server-local wall clock to
-- UTC. This ALTER re-asserts the exact type/nullability so fresh and
-- baselined databases converge, and documents the semantic switch.
--
-- Existing rows: values written by the old code were wall-clock in the
-- server's timezone. If that server ran in UTC (the Docker image does),
-- existing values are already correct UTC. If it ran in another
-- timezone, old published_at/fetched_at values are off by that offset;
-- they are not rewritten here because the original offset is not
-- recorded anywhere. New rows are always true UTC instants.

ALTER TABLE article
    MODIFY published_at DATETIME(6) NULL,
    MODIFY fetched_at   DATETIME(6) NOT NULL;
