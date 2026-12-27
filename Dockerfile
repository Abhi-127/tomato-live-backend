# Stage 1: Build JAR using Google Maven Central mirror (no 429 rate limit)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
RUN mkdir -p /root/.m2 && printf '<settings><mirrors><mirror><id>google-maven-central</id><name>GCS Maven Central mirror</name><url>https://maven-central.storage-download.googleapis.com/maven2</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>' > /root/.m2/settings.xml
COPY . .
RUN mvn clean package -Dmaven.test.skip=true

# Stage 2: Run JAR
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]