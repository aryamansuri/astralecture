# ── Build stage ───────────────────────────────────────────────────────────────
FROM maven:3.9.7-eclipse-temurin-21 AS build

WORKDIR /app
COPY pom.xml .
# Download dependencies first (cached layer)
RUN mvn dependency:go-offline -q

COPY src ./src
RUN mvn package -DskipTests -q

# ── Runtime stage ─────────────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy

WORKDIR /app
COPY --from=build /app/target/astralecture-backend-*.jar app.jar

# Health check via Spring Actuator
HEALTHCHECK --interval=10s --timeout=5s --retries=10 \
    CMD curl -f http://localhost:8080/actuator/health || exit 1

EXPOSE 8080

# Enable virtual threads (Project Loom) for WebSocket handler
ENTRYPOINT ["java", "-jar", "app.jar"]