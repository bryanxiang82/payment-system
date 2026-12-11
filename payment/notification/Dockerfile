FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /src

COPY . .
RUN if [ ! -f target/payment-notification.jar ]; then \
      mvn -q -DskipTests package; \
    fi

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/payment-notification.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
