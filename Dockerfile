# Stage 1: build the jar with Maven (JDK). Multi-arch images, so this is arm64 on an M1.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
# Download dependencies first so this layer is cached until pom.xml changes.
RUN mvn -q dependency:go-offline
COPY src src
RUN mvn -q -DskipTests package

# Stage 2: run it with only a JRE.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system app && mkdir data && chown app data
USER app
COPY --from=build /build/target/job-watcher-*.jar app.jar
# Keep the heap small; the pod has a memory limit.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "app.jar"]
