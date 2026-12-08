FROM node:20-alpine AS assets
WORKDIR /work/frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM eclipse-temurin:25-jdk-alpine AS build
WORKDIR /app
COPY backend/gradlew backend/build.gradle.kts backend/settings.gradle.kts ./
COPY backend/gradle ./gradle
COPY backend/src ./src
COPY --from=assets /work/frontend/dist/ ./src/main/resources/static/
RUN chmod +x ./gradlew && ./gradlew bootJar --no-daemon

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -S ultracker && adduser -S ultracker -G ultracker
COPY --from=build /app/build/libs/*.jar app.jar
USER ultracker
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
