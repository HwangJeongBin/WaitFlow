FROM eclipse-temurin:21-jdk-alpine AS build

WORKDIR /workspace

COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre-alpine

RUN addgroup -S waitflow && adduser -S waitflow -G waitflow

WORKDIR /app
COPY --from=build /workspace/target/waitflow-*.jar app.jar

USER waitflow
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
