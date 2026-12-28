# ── Stage 1: build the Spring Boot jar ───────────────────────────────────────
FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /app

# Copy Maven wrapper and pom first so dependency layers are cached separately
COPY .mvn/ .mvn/
COPY mvnw mvnw.cmd pom.xml ./
RUN ./mvnw dependency:go-offline -q

# Copy source and build (frontend must already be built into src/main/resources/static)
COPY src/ src/
RUN ./mvnw package -DskipTests -q

# ── Stage 2: minimal runtime image ───────────────────────────────────────────
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Non-root user for least-privilege runtime
RUN addgroup -S skylens && adduser -S skylens -G skylens
USER skylens

COPY --from=build /app/target/*.jar app.jar

# Spring Boot default port
EXPOSE 8080

# Pass JVM flags via JAVA_OPTS; override Spring config via environment variables
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
