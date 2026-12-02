# 1단계: Java 21 + 프로젝트 Gradle Wrapper로 빌드
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY . .
RUN chmod +x gradlew && ./gradlew clean bootJar -x test --no-daemon

# 2단계: 실행 이미지 (비루트 사용자 + 스냅샷 디렉터리 쓰기 권한 + 컨테이너 메모리 비율 제한)
FROM eclipse-temurin:21-jre
RUN groupadd -r app && useradd -r -g app -s /sbin/nologin app \
    && mkdir -p /app/data && chown -R app:app /app
WORKDIR /app
COPY --from=build --chown=app:app /app/build/libs/*.jar app.jar
USER app

# Render에서 자동으로 PORT 환경변수를 주입해 줌
EXPOSE 8081

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
