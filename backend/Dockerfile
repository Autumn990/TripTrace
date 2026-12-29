# Stage 1: Maven build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

# Stage 2: Minimal runtime (non-root)
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN apk add --no-cache fontconfig font-wqy-zenhei \
    && fc-cache -fv \
    && addgroup -S app && adduser -S app -G app \
    && mkdir -p /app/data/uploads \
    && chown -R app:app /app

COPY --from=build /workspace/target/*.jar /app/app.jar
USER app

EXPOSE 8080
ENV MEDIA_STORAGE_DIR=/app/data/uploads

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/api/status || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
