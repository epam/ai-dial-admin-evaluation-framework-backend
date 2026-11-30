# Build stage
FROM gradle:9.7.1-jdk25-alpine AS builder
WORKDIR /build-workspace

COPY build.gradle .
COPY settings.gradle .
COPY gradle.properties .
COPY lombok.config .
COPY src/ src/
COPY evaluation-runner-core/ evaluation-runner-core/
COPY eval-cli/ eval-cli/

RUN gradle --no-daemon :clean :bootJar

# Runtime stage
FROM amazoncorretto:25-alpine AS runtime
WORKDIR /app

RUN adduser -u 1001 --disabled-password --gecos "" appuser && \
    mkdir -p /app/data && \
    chown -R appuser:appuser /app

# Upgrade every installed OS package, including the release 0.5 findings in libcrypto3, libssl3,
# libx11, libxi, libxrender, libxtst, musl, musl-utils and zlib. Do not install unused libraries.
# Build with --pull --no-cache to avoid reusing a stale base image or this upgrade layer.
RUN apk --no-cache upgrade && \
    apk add --no-cache bash

COPY --from=builder --chown=appuser:appuser /build-workspace/build/libs/ai-dial-admin-evaluation-framework-backend*.jar ./app.jar
COPY --chown=appuser:appuser docker-entrypoint.sh /usr/local/bin/

RUN chmod +x /usr/local/bin/docker-entrypoint.sh

USER appuser

EXPOSE 8080 9464

HEALTHCHECK --start-period=30s --interval=1m --timeout=3s --retries=3 \
    CMD wget --no-verbose --tries=1 --spider http://localhost:8080/api/v1/health || exit 1

ENTRYPOINT ["docker-entrypoint.sh"]
