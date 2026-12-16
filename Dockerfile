FROM eclipse-temurin:21-jdk-alpine

WORKDIR /app
COPY lib/ ./lib/
COPY chatapp/SecurityUtil.java ./chatapp/SecurityUtil.java
COPY chatapp/EmailService.java ./chatapp/EmailService.java
COPY server/WaylinkCloudServer.java ./server/WaylinkCloudServer.java

RUN mkdir -p out && javac -cp "lib/*" -d out chatapp/SecurityUtil.java chatapp/EmailService.java server/WaylinkCloudServer.java

EXPOSE 8887
CMD ["java", "-cp", "out:lib/*", "server.WaylinkCloudServer"]
