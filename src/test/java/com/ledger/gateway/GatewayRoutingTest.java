package com.ledger.gateway;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 라우팅: backend·ledger-api 자리에 MockWebServer 를 두고, 경로에 따라 맞는 서비스로 그대로 전달하는지 본다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class GatewayRoutingTest {

    private static final MockWebServer backend = started();
    private static final MockWebServer ledger = started();

    @Autowired
    private WebTestClient webTestClient;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("BACKEND_URI", () -> "http://localhost:" + backend.getPort());
        registry.add("LEDGER_API_URI", () -> "http://localhost:" + ledger.getPort());
    }

    @AfterAll
    static void stop() {
        backend.close();
        ledger.close();
    }

    @BeforeEach
    void drain() throws InterruptedException {
        // 앞 테스트가 남긴 기록 비우기
        while (backend.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
        }
        while (ledger.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
        }
    }

    @Test
    @DisplayName("/api/v1/ledger/** 는 ledger-api 로, 쿼리스트링·헤더와 함께 그대로 보낸다")
    void ledgerRoute() throws InterruptedException {
        ledger.enqueue(json(200, """
                {"content":[],"totalElements":0}"""));

        webTestClient.get().uri("/api/v1/ledger/transactions?eventType=REVERSAL&page=0")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Response-Source", "gateway")
                .expectBody().jsonPath("$.totalElements").isEqualTo(0);

        RecordedRequest recorded = ledger.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getTarget()).isEqualTo("/api/v1/ledger/transactions?eventType=REVERSAL&page=0");
        assertThat(recorded.getHeaders().get("X-Request-Source")).isEqualTo("gateway");
    }

    @Test
    @DisplayName("나머지 /api/v1/** 는 backend 로, 본문과 X-Member-Id 헤더를 그대로 보낸다")
    void backendRoute() throws InterruptedException {
        backend.enqueue(json(201, """
                {"orderNo":7}"""));

        webTestClient.post().uri("/api/v1/orders")
                .header("X-Member-Id", "3")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sellerId":4,"payMethod":"CARD","totalAmount":1000,"depositAmount":0}""")
                .exchange()
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.orderNo").isEqualTo(7);

        RecordedRequest recorded = backend.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getMethod()).isEqualTo("POST");
        assertThat(recorded.getTarget()).isEqualTo("/api/v1/orders");
        assertThat(recorded.getHeaders().get("X-Member-Id")).isEqualTo("3");
        assertThat(recorded.getBody().utf8()).contains("\"sellerId\":4");
        assertThat(ledger.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("/api/v1/ledgers 처럼 이름만 비슷한 경로는 원장으로 가지 않는다")
    void prefixIsSegmentAware() throws InterruptedException {
        backend.enqueue(json(404, """
                {"status":404,"error":"Not Found","message":"x"}"""));

        webTestClient.get().uri("/api/v1/ledgers").exchange().expectStatus().isNotFound();

        assertThat(backend.takeRequest(5, TimeUnit.SECONDS).getTarget()).isEqualTo("/api/v1/ledgers");
    }

    @Test
    @DisplayName("서비스의 오류 응답(409 등)은 상태·본문 그대로 전달한다")
    void passesErrorsThrough() {
        ledger.enqueue(json(409, """
                {"status":409,"error":"Conflict","message":"이미 마감된 기간입니다."}"""));

        webTestClient.post().uri("/api/v1/ledger/periods/2026-11/close")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.message").isEqualTo("이미 마감된 기간입니다.");
    }

    @Test
    @DisplayName("조회(GET)는 503 이면 다시 시도한다")
    void retriesGetOn503() {
        backend.enqueue(json(503, """
                {"status":503}"""));
        backend.enqueue(json(200, """
                {"totalElements":1}"""));

        webTestClient.get().uri("/api/v1/members").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.totalElements").isEqualTo(1);
    }

    @Test
    @DisplayName("쓰기(POST)는 503 이어도 다시 시도하지 않는다 (중복 기록 방지)")
    void doesNotRetryPost() throws InterruptedException {
        // 응답은 하나만 둔다: 다시 시도하면 두 번째 요청이 응답을 받지 못해 503 이 아닌 504 가 된다
        backend.enqueue(json(503, """
                {"status":503,"error":"Service Unavailable","message":"원장 서비스에 연결할 수 없습니다."}"""));

        webTestClient.post().uri("/api/v1/members/join")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("""
                        {"email":"a@b.c"}""")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.message").isEqualTo("원장 서비스에 연결할 수 없습니다.");

        assertThat(backend.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
        assertThat(backend.takeRequest(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("API 문서: /ledger/v3/api-docs → ledger-api 의 /v3/api-docs")
    void apiDocs() throws InterruptedException {
        ledger.enqueue(json(200, """
                {"openapi":"3.1.0"}"""));

        webTestClient.get().uri("/ledger/v3/api-docs").exchange().expectStatus().isOk();

        assertThat(ledger.takeRequest(5, TimeUnit.SECONDS).getTarget()).isEqualTo("/v3/api-docs");
    }

    @Test
    @DisplayName("맞는 라우트가 없으면 같은 오류 모양으로 404")
    void noRoute() {
        webTestClient.get().uri("/internal/ledger/data").exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.error").isEqualTo("Not Found")
                .jsonPath("$.message").exists()
                .jsonPath("$.timestamp").exists();
    }

    private static MockWebServer started() {
        MockWebServer server = new MockWebServer();
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return server;
    }

    private static MockResponse json(int code, String body) {
        return new MockResponse.Builder()
                .code(code)
                .addHeader("Content-Type", "application/json")
                .body(body)
                .build();
    }
}
