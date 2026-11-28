# syntax=docker/dockerfile:1

# ---- Build: compile the Spring Boot jar with Maven on Temurin 21 ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# Resolve dependencies in their own layer so source-only changes rebuild fast
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q -DskipTests package \
    && cp target/server-*.jar /build/app.jar

# ---- Run: slim Temurin 21 JRE ----
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S app && adduser -S -G app app \
    && mkdir -p /app/uploads \
    && chown -R app:app /app

COPY --from=build --chown=app:app /build/app.jar /app/app.jar

USER app

# Tuned for a 512 MB container (Render free plan):
# - heap capped at 65% of the container limit, leaving room for metaspace,
#   code cache and thread stacks
# - SerialGC: smallest footprint on a single (fractional) CPU
# - C1 only (TieredStopAtLevel=1): faster startup and a smaller code cache
# - exit on OOM so Render restarts the container instead of leaving it wedged
# Override at deploy time by setting JAVA_OPTS.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=65 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=64m -XX:MaxMetaspaceSize=192m -XX:+ExitOnOutOfMemoryError"

# Render injects PORT; application.properties reads server.port=${PORT:8080}
EXPOSE 8080

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
