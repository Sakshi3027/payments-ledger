# build from the repo root: docker build -f consumer/Dockerfile .
FROM eclipse-temurin:21-jdk AS build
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
