FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY tomato-backend/pom.xml .
RUN mvn -q dependency:go-offline
COPY tomato-backend/src ./src
RUN mvn -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+UseSerialGC -Xss512k"
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
