# ===== 构建阶段 =====
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# 先拷贝 pom 拉取依赖，利用镜像层缓存
COPY pom.xml .
RUN mvn -q -B -DskipTests dependency:resolve

# 再拷贝源码打包（跳过测试）
COPY src ./src
RUN mvn -q -B -DskipTests package

# ===== 运行阶段 =====
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/lk-sales-agent-1.0.0.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
