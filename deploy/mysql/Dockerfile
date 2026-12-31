# Build must fail closed if either pinned, Oracle-signed update is unavailable.
FROM mysql:8.4@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea AS server
ARG TARGETARCH
USER root
COPY patches/${TARGETARCH}/ /opt/insightfeed-patches/
# Non-root-only runtime: retain the original entrypoint, mysql client and
# mysqldump, but remove the optional shell package and root-only gosu.
RUN set -eu; cd /opt/insightfeed-patches; \
    sha256sum -c ORACLE-PINS.sha256; \
    set -- ./*.rpm; [ "$#" = 2 ]; \
    for package in "$@"; do rpm -K "$package" | grep -F 'digests signatures OK'; done; \
    rpm -Uvh "$@"; \
    test "$(rpm -q --qf '%{VERSION}-%{RELEASE}' shadow-utils)" = '4.9-17.el9_9.1'; \
    test "$(rpm -q --qf '%{VERSION}-%{RELEASE}' sqlite-libs)" = '3.34.1-13.el9_9'; \
    rm -rf /opt/insightfeed-patches; \
    rpm -e --test mysql-shell; rpm -e mysql-shell; \
    rm -rf /usr/lib/mysqlsh; rm -f /usr/local/bin/gosu; mkdir -p /var/lib/mysql /var/run/mysqld; chown mysql:mysql /var/lib/mysql /var/run/mysqld; \
    test ! -e /usr/local/bin/gosu; test ! -e /usr/bin/mysqlsh; \
    command -v mysqld mysql mysqldump mysqladmin; test -x /usr/local/bin/docker-entrypoint.sh
# Export the prepared filesystem without the original image layers.
FROM scratch
COPY --from=server / /
USER 999:999
VOLUME ["/var/lib/mysql"]
EXPOSE 3306
ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
CMD ["mysqld"]
