package com.ledger.gateway.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.ConnectException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * 게이트웨이가 직접 만드는 오류 응답(뒤 서비스가 꺼짐·응답 없음·맞는 라우트 없음)을
 * backend·ledger-api 와 같은 모양 {@code {timestamp, status, error, message}} 로 돌려준다.
 * board 는 이 모양의 message 를 화면에 보여 준다 (lib/backend.ts).
 *
 * <p>뒤 서비스가 보낸 오류 응답(400·404·409 …)은 여기를 거치지 않고 그대로 전달된다.
 */
@Component
@Order(-2) // 스프링 기본 오류 처리기(-1)보다 먼저
public class GatewayErrorHandler implements WebExceptionHandler {

    static final String UNAVAILABLE = "서비스에 연결할 수 없습니다. 잠시 후 다시 시도하세요.";
    static final String TIMEOUT = "서비스가 제시간에 응답하지 않았습니다. 잠시 후 다시 시도하세요.";

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final JsonMapper json;

    public GatewayErrorHandler(JsonMapper json) {
        this.json = json;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.error(ex);
        }
        Problem problem = describe(ex);
        if (problem.status().is5xxServerError()) {
            log.warn("{} {} -> {} ({})", exchange.getRequest().getMethod(), exchange.getRequest().getPath(),
                    problem.status().value(), ex.toString());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", problem.status().value());
        body.put("error", reason(problem.status()));
        body.put("message", problem.message());

        response.setStatusCode(problem.status());
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(json.writeValueAsBytes(body));
        return response.writeWith(Mono.just(buffer));
    }

    private record Problem(HttpStatusCode status, String message) {
    }

    private static Problem describe(Throwable ex) {
        if (causedBy(ex, ConnectException.class)) {
            return new Problem(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
        }
        if (causedBy(ex, TimeoutException.class)) {
            return new Problem(HttpStatus.GATEWAY_TIMEOUT, TIMEOUT);
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode status = rse.getStatusCode();
            return switch (status.value()) {
                case 404 -> new Problem(status, "요청한 API 를 찾을 수 없습니다.");
                case 503 -> new Problem(status, UNAVAILABLE);
                case 504 -> new Problem(status, TIMEOUT);
                default -> new Problem(status, rse.getReason() != null ? rse.getReason() : reason(status));
            };
        }
        return new Problem(HttpStatus.BAD_GATEWAY, "게이트웨이에서 요청을 전달하지 못했습니다.");
    }

    private static boolean causedBy(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static String reason(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.getReasonPhrase() : status.toString();
    }
}
