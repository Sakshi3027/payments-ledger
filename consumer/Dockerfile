# build from the repo root: docker build -f consumer/Dockerfile .
# the jar runs anywhere, so build it on the builder's own arch and only
# the jre layer below is per platform (no gradle under qemu for arm64)
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew ./
COPY gradle gradle
COPY consumer consumer
RUN ./gradlew --no-daemon -p consumer bootJar -x test && cp consumer/build/libs/*.jar /app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system activity
USER activity
COPY --from=build /app.jar /app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
