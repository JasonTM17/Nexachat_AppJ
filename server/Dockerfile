# Build and run a layered Spring Boot image (linux/amd64 digests pinned).
FROM maven:3.10.0-eclipse-temurin-21-noble@sha256:c146cec15b48eabce469674b6677d89cab582cbd9de48194d0800464b528644a AS build
WORKDIR /build

# Resolve dependencies before copying source so ordinary code edits reuse this layer.
# Maven Central rate-limits shared CI egress (HTTP 429); retry transient failures
# with backoff on both passes. The aether.transport.http.retryHandler.* keys are
# the resolver-2.x names for this image's Maven 3.10 line; the maven.wagon.* keys
# only take effect if the wagon transport is ever selected.
# docker-settings.xml mirrors `central` to Google's GCS replica: the mirror
# serves byte-identical artifacts from a different egress host, which evades
# Maven Central's per-IP 429 rate limit on shared builder egress entirely.
COPY pom.xml docker-settings.xml ./
RUN mvn -B -s docker-settings.xml -DskipTests \
      -Daether.transport.http.retryHandler.count=5 \
      -Daether.transport.http.retryHandler.interval=5000 \
      -Daether.transport.http.retryHandler.serviceUnavailable=429,503 \
      -Dmaven.wagon.http.retryHandler.count=5 \
      -Dmaven.wagon.httpconnectionManager.ttlSeconds=25 \
      dependency:go-offline

COPY src ./src
RUN mvn -B -s docker-settings.xml -DskipTests \
      -Daether.transport.http.retryHandler.count=5 \
      -Daether.transport.http.retryHandler.interval=5000 \
      -Daether.transport.http.retryHandler.serviceUnavailable=429,503 \
      -Dmaven.wagon.http.retryHandler.count=5 \
      -Dmaven.wagon.httpconnectionManager.ttlSeconds=25 \
      package
RUN set -eu; \
    set -- target/*.jar; \
    test -f "$1"; \
    cp "$1" application.jar; \
    java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:21-jre-noble@sha256:db724162e4ff5f71fa0a2815026314d9e5e0e9a139f49be1d4717e6930e93341 AS runtime

# curl is used only by the container health check.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd --system --gid 10001 nexachat \
    && useradd --system --uid 10001 --gid nexachat --no-create-home \
       --shell /usr/sbin/nologin nexachat

WORKDIR /app

# Copy stable layers first so application-only changes do not invalidate dependencies.
COPY --from=build --chown=nexachat:nexachat /build/extracted/dependencies/ ./
COPY --from=build --chown=nexachat:nexachat /build/extracted/spring-boot-loader/ ./
COPY --from=build --chown=nexachat:nexachat /build/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=nexachat:nexachat /build/extracted/application/ ./

RUN mkdir -p /app/data/uploads && chown -R nexachat:nexachat /app

USER nexachat

# AppCDS training (build-time only). It is derived from the runtime stage so the
# archive is produced by the exact JRE and /app layout that will load it. The
# context exits right after refresh; the database connection pool is never
# opened and Flyway/schedulers are disabled, so no DB or network is needed.
# The JVM flags mirror the Render profile: the archive is more useful when it
# records the same GC and JIT configuration the runtime will use.
FROM runtime AS cds
RUN java \
      -Dspring.context.exit=onRefresh \
      -XX:ArchiveClassesAtExit=/app/application.jsa \
      -XX:MaxRAMPercentage=50.0 \
      -XX:+UseSerialGC \
      -Xss512k \
      -XX:MaxMetaspaceSize=192m \
      -XX:ActiveProcessorCount=1 \
      -XX:TieredStopAtLevel=1 \
      -Dspring.profiles.active=prod,render,json-logs \
      -Dspring.datasource.url=jdbc:postgresql://127.0.0.1:1/nexachat \
      -Dspring.datasource.username=nexachat \
      -Dspring.datasource.password=cds-training-only \
      -Dnexachat.jwt.secret=cds-training-only-secret-cds-training-only-secret-cds-training-only-secret \
      -Dnexachat.auth.refresh-replay.key=BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc= \
      -DSTORAGE_ROOT=/app/data/uploads \
      -Dspring.flyway.enabled=false \
      -Dspring.jpa.hibernate.ddl-auto=none \
      -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
      -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
      -Dspring.datasource.hikari.initialization-fail-timeout=-1 \
      -Dspring.datasource.hikari.connection-timeout=1000 \
      -Dnexachat.reminders.enabled=false \
      -Dserver.port=0 \
      -jar /app/application.jar

FROM runtime AS final
COPY --from=cds /app/application.jsa /app/application.jsa

# Release identity baked at image build time (after AppCDS so layer caches stay warm).
# Empty defaults preserve OpsReleaseMetadata fallback behavior; runtime env vars still override.
ARG NEXACHAT_BUILD_SHA=""
ARG NEXACHAT_BUILD_VERSION=""
ARG NEXACHAT_BUILD_BUILT_AT=""
ENV NEXACHAT_BUILD_SHA=${NEXACHAT_BUILD_SHA} \
    NEXACHAT_BUILD_VERSION=${NEXACHAT_BUILD_VERSION} \
    NEXACHAT_BUILD_BUILT_AT=${NEXACHAT_BUILD_BUILT_AT}

# Fallback release identity for direct Docker builds (such as Render) that do
# not pass NEXACHAT_BUILD_VERSION / NEXACHAT_BUILD_BUILT_AT build arguments.
COPY --chown=nexachat:nexachat RELEASE_VERSION /app/release-version
RUN date -u +%Y-%m-%dT%H:%M:%SZ > /app/build-built-at

EXPOSE 8080

# -Xshare stays on "auto": if the archive is ever unusable the JVM logs a
# warning and falls back instead of refusing to start.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom -XX:SharedArchiveFile=/app/application.jsa"

HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD curl -fsS http://localhost:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["sh", "-c", "export NEXACHAT_BUILD_VERSION=\"${NEXACHAT_BUILD_VERSION:-$(tr -d '\\r\\n' < /app/release-version 2>/dev/null || true)}\" NEXACHAT_BUILD_BUILT_AT=\"${NEXACHAT_BUILD_BUILT_AT:-$(tr -d '\\r\\n' < /app/build-built-at 2>/dev/null || true)}\"; exec java $JAVA_OPTS -jar /app/application.jar"]
