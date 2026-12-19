FROM eclipse-temurin:21-jre
WORKDIR /app
COPY commerce/target/commerce-1.0.jar app.jar
ENV TZ=UTC
ENTRYPOINT ["java","-jar","app.jar"]
