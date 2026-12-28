-- V2 (H2): article timestamps become UTC instants (java.time.Instant),
-- which Hibernate maps to TIMESTAMP WITH TIME ZONE on H2.
-- (On MySQL the same Instant maps to DATETIME(6) with serverTimezone=UTC;
-- see the MySQL V2 for the existing-data semantics.)

ALTER TABLE article ALTER COLUMN published_at TIMESTAMP(6) WITH TIME ZONE;
ALTER TABLE article ALTER COLUMN fetched_at TIMESTAMP(6) WITH TIME ZONE;
