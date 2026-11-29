# Mehrstufiger Build fuer den batch-writer.
# Baut das Modul im Eltern-POM mit Java 21 und kopiert das JAR in ein schlankes JRE-Image.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

# Zuerst POMs kopieren fuer besseres Docker-Layer-Caching.
COPY pom.xml .
COPY chat-service/pom.xml chat-service/pom.xml
COPY batch-writer/pom.xml batch-writer/pom.xml

# Quellcode des batch-writer kopieren und ohne Tests bauen (Tests laufen separat in S1).
COPY batch-writer/src batch-writer/src
RUN mvn -pl batch-writer -am package -DskipTests -B

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /workspace/batch-writer/target/batch-writer-*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
