# Multi-stage build for FinVault Spring Boot 3 Backend (Java 21)
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline
COPY src src
RUN ./mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S finvault && adduser -S finvault -G finvault \
    && mkdir -p /data/finance-vault \
    && chown -R finvault:finvault /app /data/finance-vault
COPY --from=build /src/target/finvault-backend-*.jar /app/finvault-backend.jar
USER finvault
ENV FINVAULT_SERVER_ADDRESS=0.0.0.0 \
    FINVAULT_SERVER_PORT=8085 \
    FINVAULT_STORAGE_ROOT=/data/finance-vault
EXPOSE 8085
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8085/api/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-jar", "/app/finvault-backend.jar"]
