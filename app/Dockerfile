FROM node:22 AS frontend
WORKDIR /ui
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM gradle:8.14.3-jdk21 AS backend-source
WORKDIR /app
COPY settings.gradle build.gradle ./
COPY src ./src

FROM backend-source AS acceptance
CMD ["gradle", "--no-daemon", "test"]

FROM backend-source AS backend
COPY --from=frontend /ui/dist ./src/main/resources/static
RUN --mount=type=cache,id=ticketing-gradle,target=/var/cache/gradle,sharing=locked \
    gradle --gradle-user-home /var/cache/gradle --no-daemon --max-workers=2 bootJar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=backend /app/build/libs/ticketing-system.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
