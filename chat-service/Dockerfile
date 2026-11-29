# Mehrstufiger Build fuer den chat-service.
# Baut das Modul im Eltern-POM mit Java 21 und kopiert nur das fertige JAR ins schlanke Laufzeit-Image.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

# Zuerst POMs kopieren, damit Docker die Maven-Abhaengigkeiten zwischenspeichern kann.
COPY pom.xml .
COPY chat-service/pom.xml chat-service/pom.xml
COPY batch-writer/pom.xml batch-writer/pom.xml

# Quellcode des chat-service kopieren und ohne Tests bauen (Tests laufen separat in S1).
COPY chat-service/src chat-service/src
RUN mvn -pl chat-service -am package -DskipTests -B

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /workspace/chat-service/target/chat-service-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
