FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /src
COPY App.java .
RUN javac -d out App.java

# 2022 жылғы патчталмаған ескі Ubuntu 22.04 образы (ішінде HIGH/CRITICAL CVE көп)
FROM ubuntu:jammy-20220428
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y openjdk-8-jre-headless && rm -rf /var/lib/apt/lists/*
WORKDIR /app
ARG APP_VERSION=v1
ARG FAIL_PERCENT=0
ENV APP_VERSION=$APP_VERSION FAIL_PERCENT=$FAIL_PERCENT
COPY --from=build /src/out .
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app", "App"]
