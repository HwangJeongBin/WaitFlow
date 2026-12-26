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

# Image를 만든 commit. 실행할 때 바꾸는 값이 아니며, 없으면 버전을 모르는 것으로 처리한다.
ARG GIT_SHA=
ENV WAITFLOW_BUILD_GIT_SHA=$GIT_SHA

USER waitflow
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
