FROM eclipse-temurin:21-jdk-alpine

WORKDIR /app
COPY lib/Java-WebSocket-1.5.7.jar lib/jakarta.activation-2.0.1.jar lib/jakarta.mail-2.0.1.jar lib/postgresql-42.7.4.jar lib/slf4j-api-2.0.16.jar lib/slf4j-nop-2.0.16.jar ./lib/
COPY chatapp/SecurityUtil.java ./chatapp/SecurityUtil.java
COPY chatapp/JwtUtil.java ./chatapp/JwtUtil.java
COPY chatapp/EmailService.java ./chatapp/EmailService.java
COPY server/ ./server/

RUN mkdir -p out && javac -cp "lib/*" -d out chatapp/SecurityUtil.java chatapp/JwtUtil.java chatapp/EmailService.java server/*.java

EXPOSE 8887
CMD ["java", "-cp", "out:lib/*", "server.WaylinkCloudServer"]
