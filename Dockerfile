# ---- Stage 1: Build executable JAR with preinstalled Maven & Java 21 JDK ----
FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /workspace/backend

COPY backend/pom.xml ./pom.xml
COPY backend/settings-docker.xml ./settings-docker.xml
COPY backend/src ./src

RUN mvn -B -ntp -s settings-docker.xml -Dmaven.test.skip=true package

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
