package com.ledger.gateway;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;

/**
 * 뒤 서비스가 꺼져 있으면 board 가 읽을 수 있는 오류 모양으로 503 을 준다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class GatewayDownstreamDownTest {

    private static final int CLOSED_PORT = closedPort();

    @Autowired
    private WebTestClient webTestClient;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("BACKEND_URI", () -> "http://localhost:" + CLOSED_PORT);
        registry.add("LEDGER_API_URI", () -> "http://localhost:" + CLOSED_PORT);
    }

    @Test
    @DisplayName("ledger-api 가 꺼져 있으면 503 {timestamp, status, error, message}")
    void ledgerDown() {
        webTestClient.get().uri("/api/v1/ledger/trial-balance").exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("Service Unavailable")
                .jsonPath("$.message").isEqualTo("서비스에 연결할 수 없습니다. 잠시 후 다시 시도하세요.")
                .jsonPath("$.timestamp").exists();
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
