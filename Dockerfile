# syntax=docker/dockerfile:1

# 1. Build the React PWA. Vite writes to ../src/main/resources/static.
FROM oven/bun:1.4.5-alpine AS frontend
WORKDIR /workspace

COPY frontend/package.json frontend/bun.lock ./frontend/
RUN cd frontend && bun install --frozen-lockfile

COPY frontend/ ./frontend/
RUN mkdir -p src/main/resources/static \
    && cd frontend \
    && bun run build

# 2. Build the Spring Boot jar with the built PWA embedded in classpath:/static.
FROM maven:3.9.9-eclipse-temurin-21 AS backend
WORKDIR /workspace

COPY pom.xml ./
RUN mvn -B -ntp -DskipTests dependency:go-offline

COPY src/ ./src/
COPY --from=frontend /workspace/src/main/resources/static/ ./src/main/resources/static/
RUN mvn -B -ntp -DskipTests package

# 3. Small runtime image running as a non-root user.
FROM eclipse-temurin:21-jre-jammy AS runtime

RUN groupadd --system --gid 10001 beam \
    && useradd --system --uid 10001 --gid beam --home-dir /app --shell /usr/sbin/nologin beam \
    && mkdir -p /app/data/files \
    && chown -R beam:beam /app

WORKDIR /app

COPY --from=backend --chown=beam:beam /workspace/target/beam-*.jar /app/beam.jar

USER beam

# /app/data holds the default H2 database (./data/beamdb) and relay files
# (./data/files). Mount a volume there to keep relay files across containers.
ENV PORT=8080 \
    APP_STORAGE_PATH=/app/data/files

EXPOSE 8080
VOLUME ["/app/data"]

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/beam.jar"]
