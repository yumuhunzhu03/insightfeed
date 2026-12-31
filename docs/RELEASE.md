# Candidate release and verification

The source-name snapshot and canonical URL digest are introduced by V11.
Reconcile canonical collisions on an independent restore before upgrading.
Retain the matching pre-upgrade backup for rollback. Keep model requests
disabled during acceptance and review ambiguous prior outcomes before retrying.

## Chinese history regression

Use only disposable loopback databases. Start with an empty utf8mb4 schema
and run the application with Flyway target 10 and JPA DDL validation disabled
for fixture setup only. Stop the app, import scripts/history-v10.sql with
`mysql --default-character-set=utf8mb4` and verify that HEX(name) for source 1
is E58E86E58FB2E69DA5E6BA90. Restart with normal validation and no target
override. Verify that HEX(source_name_at_fetch) matches the pre-upgrade value.
Set SERVER_PORT and a synthetic INSIGHTFEED_ADMIN_TOKEN beginning with
`synthetic-round2-browser-` for the app and test process. Run
`python3 scripts/check-history.py` once. It renames the synthetic source
and verifies the original name, Chinese title, summary and tags in detail
and filtered search responses.

In the controlled MySQL 8.4.13 reproduction, a latin1 client interpreting
UTF-8 fixture bytes corrupted the stored name before migration. Both V11
and HTTP preserved the stored value. The original failing script was
unavailable, so its exact cause remains unconfirmed. The explicit utf8mb4
case passed on 8.0.44 and 8.4.13. These checks do not repair damaged data.

## Runtime gate

The application pins the official Temurin 21 Jammy JRE and runs Java
directly as a non-root user. The [MySQL build](../deploy/mysql/README.md)
requires signed vendor updates and exports a single runtime layer.
Supply the matching RPMs before building. Keep the database on the internal
network and publish only the application on loopback.

Run `bash scripts/check-runtime-image.sh sha256:...` on the trusted local
application image to check the runtime with H2 and no external network.
Scan both final images for each deployment architecture. Verify TLS,
egress policy, load limits and independent restore before rollout.
