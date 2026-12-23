# ---------- Build Stage ----------
FROM maven:3.9.16-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS builder

WORKDIR /app

# Copy pom.xml first for dependency caching
COPY pom.xml .

# Download dependencies
RUN mvn dependency:go-offline

# Copy source code
COPY src ./src

# Build the application
RUN mvn clean package -DskipTests


# ---------- Runtime Stage ----------
FROM eclipse-temurin:25.0.5.1_2-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd

WORKDIR /app

# Copy the generated jar
COPY --from=builder /app/target/*.jar app.jar

# Expose Spring Boot port
EXPOSE 8081

# The runtime account password is persisted outside the application image.
# This wrapper loads it for the normal process; the Flyway container overrides
# the entrypoint and reads its separate migration credential directly.
ENTRYPOINT ["bash", "-lc", "if [ -f /runtime/password ]; then export SPRING_DATASOURCE_PASSWORD=\"$(cat /runtime/password)\"; fi; if [ -f /reporting/password ]; then export REPORTING_DATABASE_PASSWORD=\"$(cat /reporting/password)\"; fi; exec java -jar app.jar"]