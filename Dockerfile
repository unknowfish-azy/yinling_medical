# syntax=docker/dockerfile:1
# 银铃药守 —— 前后端一体化构建（多阶段，docker compose 通过 target 选择镜像）

# 1. 前端构建
FROM node:20-alpine AS web-build
WORKDIR /web
COPY ylysh-web/package*.json ./
RUN npm ci
COPY ylysh-web/ ./
RUN npm run build

# 2. 后端构建
FROM maven:3.9-eclipse-temurin-17 AS api-build
WORKDIR /app
COPY pom.xml ./
RUN mvn -B -q -DskipTests dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests package

# 3. 后端运行镜像
FROM eclipse-temurin:17-jre AS api
WORKDIR /app
COPY --from=api-build /app/target/*.jar app.jar
ENV TZ=Asia/Shanghai \
    SPRING_PROFILES_ACTIVE=dev \
    SERVER_PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=Asia/Shanghai", "-jar", "/app/app.jar"]

# 4. 前端运行镜像（Nginx 托管静态资源并反向代理 /backend）
FROM nginx:1.27-alpine AS web
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=web-build /web/dist /usr/share/nginx/html
EXPOSE 80
