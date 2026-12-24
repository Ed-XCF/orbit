FROM node:24-alpine AS console
WORKDIR /workspace/admin
COPY admin/package*.json ./
RUN npm ci
COPY admin/ ./
RUN npm run build

FROM maven:3.9.11-eclipse-temurin-25 AS build
WORKDIR /workspace/backend
COPY backend/ ./
COPY --from=console /workspace/admin/dist /workspace/admin/dist
RUN mvn -s .mvn/settings.xml -B clean package -DskipTests=true

FROM eclipse-temurin:25-jre
WORKDIR /app
ENV TZ=UTC
COPY --from=build /workspace/backend/target/orbit-0.0.1-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
