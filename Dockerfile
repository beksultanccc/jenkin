FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /src
COPY App.java .
RUN javac -d out App.java

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
ARG APP_VERSION=v1
ARG FAIL_PERCENT=0
ENV APP_VERSION=$APP_VERSION FAIL_PERCENT=$FAIL_PERCENT
COPY --from=build /src/out .
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app", "App"]
