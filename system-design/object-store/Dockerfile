# Build with the Maven wrapper inside a JDK image; nothing is installed on the host.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
# Download dependencies in their own layer so code changes don't re-download them.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -DskipTests package && cp target/object-store-*.jar /app.jar

# One image for both roles: the front end (default) and the data nodes (ROLE=datanode).
FROM eclipse-temurin:25.0.5.1_2-jre-noble
RUN useradd --system --uid 10001 app && mkdir /data && chown app /data
USER app
COPY --from=build /app.jar /app.jar
EXPOSE 8080 9000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
