# Stage 1: Build the application using Maven
FROM maven:3.9.7-eclipse-temurin-21 AS build
WORKDIR /app

# Copy the pom.xml and download dependencies first (caches dependencies between builds)
COPY pom.xml .
RUN mvn dependency:go-offline

# Copy the source code and build the application
COPY src ./src
RUN mvn clean package -DskipTests

# Stage 2: Create the lightweight runtime image
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

# Install curl for health checks and create a non-root user
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system safekeep \
    && useradd --system --gid safekeep --create-home safekeep \
    && mkdir -p /app/uploads/profiles \
    && chown -R safekeep:safekeep /app

# Copy the built jar file from the build stage
COPY --from=build --chown=safekeep:safekeep /app/target/*.jar app.jar

USER safekeep

# Default port (overridable via PORT env var on PaaS platforms)
EXPOSE 8080

# Health check — adapts to PORT if injected by host (e.g., Render)
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD sh -c 'curl -f "http://localhost:${PORT:-8080}/actuator/health" || exit 1'

ENTRYPOINT ["java", "-jar", "app.jar"]
