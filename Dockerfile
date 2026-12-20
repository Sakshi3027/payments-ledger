# build
# the jar runs anywhere, so build it on the builder's own arch and only
# the jre layer below is per platform (no gradle under qemu for arm64)
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test && cp build/libs/*.jar /app.jar

# run
FROM eclipse-temurin:21-jre
RUN useradd --system ledger
USER ledger
COPY --from=build /app.jar /app.jar
EXPOSE 8080
# container aware heap, leave room for metaspace and threads
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
