# syntax=docker/dockerfile:1

# ---- Stage 1: Build executable JAR with Maven Wrapper & Java 21 JDK ----
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace/backend

# Copy wrapper and Maven descriptor first to maximize dependency layer caching
COPY backend/mvnw ./mvnw
COPY backend/mvnw.cmd ./mvnw.cmd
COPY backend/.mvn ./.mvn
COPY backend/pom.xml ./pom.xml

RUN chmod +x ./mvnw && ./mvnw -B dependency:go-offline

# Copy application source and package (full Maven verify runs independently and in CI)
COPY backend/src ./src
RUN ./mvnw -B -DskipTests package

# ---- Stage 2: Minimal non-root Java 21 JRE runtime ----
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN addgroup -S tomato && adduser -S tomato -G tomato
WORKDIR /app

COPY --from=build --chown=tomato:tomato /workspace/backend/target/tomato-live-*.jar /app/app.jar

USER tomato

ENV PORT=9090 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC"

EXPOSE 9090

# BusyBox wget is included in alpine images; checks /actuator/health against dynamic PORT
HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=3 \
    CMD wget -q -O /dev/null "http://127.0.0.1:${PORT}/actuator/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
