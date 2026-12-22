# Stage 1: Compile server classes with JDK 21
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /build
COPY lib/Java-WebSocket-1.6.0.jar lib/jakarta.activation-2.0.1.jar lib/jakarta.mail-2.0.2.jar lib/postgresql-42.7.15.jar lib/slf4j-api-2.0.17.jar lib/slf4j-nop-2.0.17.jar ./lib/
COPY chatapp/SecurityUtil.java ./chatapp/SecurityUtil.java
COPY chatapp/JwtUtil.java ./chatapp/JwtUtil.java
COPY chatapp/EmailService.java ./chatapp/EmailService.java
COPY server/ ./server/

RUN mkdir -p out && javac -cp "lib/*" -d out chatapp/SecurityUtil.java chatapp/JwtUtil.java chatapp/EmailService.java server/*.java

# Stage 2: Minimal non-root JRE runtime image
FROM eclipse-temurin:21-jre-alpine

RUN addgroup -S waylink && adduser -S waylink -G waylink
WORKDIR /app
COPY --from=builder --chown=waylink:waylink /build/lib ./lib
COPY --from=builder --chown=waylink:waylink /build/out ./out

USER waylink
EXPOSE 8887
CMD ["java", "-cp", "out:lib/*", "server.WaylinkCloudServer"]
