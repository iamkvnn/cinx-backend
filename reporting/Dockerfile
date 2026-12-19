FROM eclipse-temurin:21-jre
WORKDIR /app
COPY reporting/target/reporting-1.0.jar app.jar
ENV TZ=UTC
ENTRYPOINT ["java","-jar","app.jar"]
