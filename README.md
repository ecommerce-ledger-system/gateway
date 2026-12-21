# gateway

E-commerce Ledger System 의 **API 게이트웨이**입니다. 바깥(board, Swagger, curl)에서 들어오는 요청의 유일한 입구(:8080)이고, 경로로 backend 와 ledger-api 에 나눠 보냅니다.
[kotlin-msa gateway](../kotlin-msa/gateway)와 같은 Spring Cloud Gateway(WebFlux) 구성을 Java 로 옮기고, Consul(`lb://`)·config-service·인증 필터를 뺐습니다. 인증/인가는 없습니다.

```
board / Swagger / curl
        │  http://localhost:8080
        ▼
     gateway ─┬─ /api/v1/ledger/**     ──► ledger-api :8082  (원장)
              ├─ /api/v1/**            ──► backend    :8081  (회원·주문·데모 데이터)
              ├─ /backend/v3/api-docs  ──► backend    /v3/api-docs
              └─ /ledger/v3/api-docs   ──► ledger-api /v3/api-docs

backend ──► ledger-api /internal/ledger/**   (게이트웨이를 거치지 않는다. 여기에는 라우트가 없다)
```

board 의 `BACKEND_URL`은 그대로 `http://localhost:8080`입니다. 원장이 backend 에 있던 때와 경로·요청·응답이 같습니다.

## 기술 스택

| 구분 | 사용 기술 |
|---|---|
| 언어 | Java 21 (Gradle toolchain, backend·ledger-api 와 같음) |
| 프레임워크 | Spring Boot 4.2.0, Spring Cloud 2026.0.0 (Gateway Server WebFlux) |
| API 문서 | springdoc-openapi 3.2.1 (webflux UI) |
| 빌드 | Gradle 9.9.3 (래퍼 포함, Groovy DSL) |
| 테스트 | JUnit 5, WebTestClient, OkHttp MockWebServer 5 |

## 시작하기

```bash
./gradlew bootRun   # http://localhost:8080
```

| 설정 | 기본값 | 내용 |
|---|---|---|
| `PORT` | `8080` | 게이트웨이 포트 |
| `BACKEND_URI` | `http://localhost:8081` | backend 주소 |
| `LEDGER_API_URI` | `http://localhost:8082` | ledger-api 주소 |

| 주소 | 내용 |
|---|---|
| http://localhost:8080/swagger-ui.html | Swagger UI. 위쪽 목록에서 `backend (회원·주문)` / `ledger-api (원장)` 선택 |
| http://localhost:8080/actuator/gateway/routes | 라우트 목록 |
| http://localhost:8080/actuator/health | 상태 |

세 서비스를 함께 띄우는 순서는 상관없지만, 원장을 쓰는 API(가입·주문)는 ledger-api 가 떠 있어야 성공합니다.

```bash
(cd ../ledger-api && ./gradlew bootRun) &
(cd ../backend && ./gradlew bootRun) &
./gradlew bootRun
```

## 동작

라우트와 필터는 [application.yml](src/main/resources/application.yml)에 있습니다.

- **라우트 순서** — `/api/v1/ledger/**`를 먼저 보고, 나머지 `/api/v1/**`는 backend 로 보냅니다. 경로·쿼리스트링·본문·헤더(`X-Member-Id` 포함)는 그대로 전달합니다.
- **공통 필터** — 요청에 `X-Request-Source: gateway`, 응답에 `X-Response-Source: gateway`를 붙입니다.
- **재시도** — `GET`만, `502`·`503`·`504`일 때 2번(100ms → 500ms 백오프). `POST`·`DELETE`는 다시 보내지 않습니다(중복 가입·주문·원장 기록 방지).
- **타임아웃** — 연결 1초, 응답 10초(backend 는 요청 안에서 ledger-api 를 최대 5초 기다리므로 그보다 길게). API 문서 라우트는 15초.
- **오류 응답** — 뒤 서비스가 보낸 오류(`400`·`404`·`409`·`503` …)는 상태·본문 그대로 전달합니다. 게이트웨이가 직접 만드는 오류(서비스 꺼짐 `503`, 응답 없음 `504`, 맞는 라우트 없음 `404`)는 backend·ledger-api 와 같은 모양 `{timestamp, status, error, message}`으로 돌려줍니다(`GatewayErrorHandler`). board 는 이 `message`를 화면에 보여 줍니다.
- **접근 로그** — 요청마다 메서드·경로·라우트·상태·처리 시간을 한 줄로 남깁니다(`AccessLogFilter`).

Swagger UI 의 "Try it out"은 각 서비스 문서의 `servers` 주소로 요청합니다. 지금은 서비스가 자기 주소(`:8081`, `:8082`)를 적으므로 게이트웨이를 거치지 않고 바로 갑니다.

## 계약 확인 (`scripts/contract-check.sh`)

board 가 부르는 API 67건(데모 데이터, 회원·주문·원장 조회, 가입·충전·주문·상태 변경 흐름, 오류, 결산 정리 분개·역분개, 지난달 마감·취소)을 차례로 호출하고 응답을 파일로 떠 둡니다. 시각은 `<ts>`로 바꿔 둡니다.

```bash
./scripts/contract-check.sh http://localhost:18080 /tmp/before   # 이관 전: backend 단독 (main)
./scripts/contract-check.sh http://localhost:8080  /tmp/after    # 이관 후: gateway → backend + ledger-api
diff -r /tmp/before /tmp/after
```

- **두 쪽 모두 막 띄운 서버(빈 인메모리 DB)에서** 돌려야 합니다. 데모 데이터 초기화가 id 시퀀스를 되돌리지 않아, 같은 서버에서 두 번 돌리면 id 가 달라집니다.
- 데모 데이터는 "지금" 기준이므로 같은 날, 가까운 시각에 떠야 합니다.

## 테스트

```bash
./gradlew test
```

| 테스트 | 보는 것 |
|---|---|
| `GatewayRoutingTest` | 경로별 라우팅(쿼리스트링·본문·`X-Member-Id` 전달, `/api/v1/ledgers`는 원장이 아님), 오류 그대로 전달, `GET`만 재시도, API 문서 경로 재작성, 라우트 없음 `404` 모양 |
| `GatewayDownstreamDownTest` | 서비스가 꺼져 있으면 `503 {timestamp, status, error, message}` |

backend·ledger-api 자리는 MockWebServer 가 대신합니다.
