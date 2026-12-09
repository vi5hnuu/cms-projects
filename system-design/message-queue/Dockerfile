# Build with the Maven wrapper inside a JDK image; nothing is installed on the host.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
# Download dependencies in their own layer so code changes don't re-download them.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -DskipTests package && cp target/message-queue-*.jar /app.jar

FROM eclipse-temurin:25.0.5.1_2-jre-noble
RUN useradd --system --uid 10001 app && mkdir /data && chown app /data
USER app
COPY --from=build /app.jar /app.jar
# The partition's segment files live here (a named volume per broker in docker-compose.yml).
VOLUME /data
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
