# Atch! Backend

Atch!는 **무엇부터 시작할지, 얼마나 걸릴지 가늠하기 어려운 사용자를 위한 스케줄러**입니다. 서울여자대학교 디지털미디어학과 졸업 프로젝트로, ADHD가 있거나 일상에서 비슷한 어려움을 겪는 성인을 고려해 만들었습니다.

예를 들어 사용자가 ‘발표 준비’를 등록하면 AI가 실행 순서에 맞는 세부 작업을 제안합니다. 사용자는 필요한 항목을 골라 저장하고, 집중 타이머로 실제 걸린 시간을 기록합니다. 백엔드는 이 기록을 일간·주간 리포트에 반영하고 다음 작업의 예상시간을 계산할 때 활용합니다.

- [Atch! 웹앱 (Vercel)](https://atch-fe.vercel.app) · iOS 앱은 Apple App Store 출시를 준비 중입니다.
- [배포 서버 API 문서 (Swagger UI)](https://api.atch.cloud/swagger-ui/index.html)

## 주요 기능

| 기능 | 사용자가 할 수 있는 일 |
| --- | --- |
| 계정·인증 | 이메일 인증 후 가입하고 로그인합니다. 비밀번호 재설정과 회원 탈퇴를 지원합니다. 소셜 로그인은 구현 예정입니다. |
| 투두·반복 일정 | 예상시간 없이도 할 일을 등록하고 캘린더에서 조회합니다. 반복 추천을 규칙으로 등록하면 해당 요일에 할 일이 자동으로 생성됩니다. |
| AI 계획 보조 | 큰 작업을 최대 5개 단계로 나누거나, 직접 입력한 예상시간을 과거 집중 기록에 맞춰 보정받습니다. |
| 집중 타이머·리포트 | 작업별로 타이머를 시작·일시정지·재개합니다. 일간·주간 리포트에서 시간대별 집중 기록, 완료율, 예상시간과 실제 시간의 차이를 확인합니다. |
| 캐릭터 보상 | 오늘의 완료율과 다음 보상까지 남은 작업 수를 확인합니다. 하루 정산으로 획득한 아이템을 캐릭터에 장착합니다. |

## 기술 스택

| 영역 | 기술과 용도 |
| --- | --- |
| 애플리케이션 | Java 21, Spring Boot 4.0.5, Spring MVC, Spring Data JPA |
| 데이터 | PostgreSQL 16에 작업·집중 기록을 저장하고, pgvector로 유사 작업을 검색합니다. Flyway로 스키마 변경 이력을 관리합니다. |
| 인증 | Spring Security와 RSA 서명 JWT로 요청을 인증하고, Redis 7.2에서 이메일 인증 코드와 리프레시 토큰 세션을 관리합니다. |
| AI | Voyage AI로 작업 설명을 임베딩하고, Claude로 작업 분해와 예상시간 보정을 수행합니다. |
| 테스트·배포 | JUnit Jupiter와 Testcontainers로 통합 테스트를 실행합니다. GitHub Actions에서 테스트 후 Docker 이미지를 Amazon ECR에 올리고 EC2에 배포하도록 구성했습니다. |

## 주요 설계 결정

### 1. 저장 응답을 받지 못해도 투두는 한 번만 생성합니다

모바일에서 저장 버튼을 누른 뒤 응답이 끊기면 앱은 저장 성공 여부를 알기 어렵습니다. 그래서 `POST /api/v1/todos`는 선택적으로 `creationRequestId`를 받습니다. 서버는 투두와 최초 응답을 같은 트랜잭션에 저장합니다. 같은 사용자가 같은 ID와 내용으로 재전송하면 최초 결과를 `200 OK`로 돌려주고, 같은 ID로 내용을 바꾸면 `409 Conflict`를 반환합니다. 같은 요청이 동시에 도착했을 때 투두가 하나만 남는 경우도 테스트합니다. [생성 코드](src/main/java/com/swu/atch/todo/service/TodoService.java) · [동시 요청 통합 테스트](src/test/java/com/swu/atch/todo/controller/TodoApiIntegrationTest.java)

### 2. 시간 예측의 기준은 사용자가 실제로 쓴 시간입니다

서버는 완료한 작업마다 사용자가 예상한 시간과 타이머로 기록한 시간을 비교합니다. 최근 기록에 더 큰 가중치를 주고, 이력이 적을수록 사용자 입력값에 가까운 기준 시간을 계산합니다. Claude는 유사 작업과 현재 작업의 맥락을 바탕으로 이 기준을 보정합니다. Claude 호출이 실패하면 서버가 계산한 기준 시간을 반환하고, 유효한 이력도 없으면 사용자가 입력한 시간을 그대로 제안합니다. [기준 시간 계산](src/main/java/com/swu/atch/ai/service/ProfileCalculator.java) · [예측 및 실패 처리](src/main/java/com/swu/atch/ai/service/TimePredictionService.java)

### 3. 미완료 작업을 이월해도 어제의 기록은 보존합니다

월요일에 끝내지 못한 작업을 화요일로 옮긴 뒤에도 월요일 리포트에는 그날의 미완료 상태가 남아야 합니다. 서버는 서울 시간 기준으로 하루가 끝나면 작업 상태를 일별 스냅샷에 저장한 뒤 미완료 작업을 다음 날로 이월합니다. 마지막 정산 위치를 DB에 기록하므로 서버가 멈췄다가 다시 실행돼도 누락 날짜부터 처리할 수 있습니다. [일일 정산 코드](src/main/java/com/swu/atch/report/service/DailySettlementService.java) · [자정 경계·누락 복구 테스트](src/test/java/com/swu/atch/session/service/TimerReportIntegrationTest.java)

## 로컬 실행

JDK 21, Docker Compose를 사용할 수 있는 Docker 환경, OpenSSL이 필요합니다. 아래 명령은 저장소 루트에서 실행합니다.

**1. 로컬 JWT 서명 키를 준비합니다.** 처음 설정할 때 한 번만 실행합니다.

```bash
mkdir -p secrets
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out secrets/local-private.pem
openssl pkey -in secrets/local-private.pem -pubout -out secrets/local-public.pem
```

**2. 저장소 루트에 `.env`를 만듭니다.** 아래의 `<...>`는 직접 정한 로컬 값으로 바꿉니다. 이메일 인증을 이용하려면 발송용 Gmail 계정과 앱 비밀번호가 필요합니다. `.env`와 `secrets/`는 Git 제외 대상입니다.

```dotenv
SPRING_PROFILES_ACTIVE=local
DB_NAME=atch
DB_USERNAME=atch
DB_PASSWORD=<로컬 DB 비밀번호>
JWT_KEY_ID=atch-local
JWT_PRIVATE_KEY_LOCATION=file:./secrets/local-private.pem
JWT_PUBLIC_KEY_LOCATION=file:./secrets/local-public.pem
EMAIL_CODE_HMAC_SECRET=<openssl rand -hex 32로 생성한 값>
MAIL_USERNAME=<발송용 Gmail 주소>
MAIL_APP_PASSWORD=<발송용 Gmail 앱 비밀번호>
```

**3. 데이터베이스와 서버를 시작합니다.** Compose가 PostgreSQL(`5432`)과 Redis(`6380`)를 띄우고, Spring Boot가 시작될 때 Flyway 마이그레이션을 적용합니다.

```bash
docker compose up -d --wait
./gradlew bootRun
```

서버가 시작되면 Swagger UI에서 요청·응답 예시를 확인할 수 있습니다. 인증이 필요한 API는 로그인으로 발급받은 액세스 토큰을 **Authorize**에 입력해 호출합니다. [로컬 Swagger UI](http://localhost:8080/swagger-ui/index.html)

기본 설정에서는 외부 AI 호출이 꺼져 있어 일반 투두와 타이머를 사용할 수 있습니다. AI 작업 분해와 시간 보정을 사용하려면 `ANTHROPIC_ENABLED=true`와 `ANTHROPIC_API_KEY`를, 유사 작업 검색까지 사용하려면 `VOYAGE_ENABLED=true`와 `VOYAGE_API_KEY`를 설정합니다.

## 테스트

Docker가 실행 중인 상태에서 아래 명령으로 테스트합니다. 통합 테스트는 Testcontainers로 전용 PostgreSQL·Redis 컨테이너를 생성하므로 로컬 서버를 먼저 띄울 필요가 없습니다. 실제 AI 제공자를 호출하는 테스트는 기본 실행에서 제외됩니다.

```bash
./gradlew test
```
