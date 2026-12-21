package com.ledger.gateway.error

import org.slf4j.LoggerFactory
import org.springframework.web.server.WebExceptionHandler
import org.springframework.core.annotation.Order
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.json.JsonMapper
import java.net.ConnectException
import java.time.Instant
import java.util.concurrent.TimeoutException

/**
 * 게이트웨이가 직접 만드는 오류 응답(뒤 서비스가 꺼짐·응답 없음·맞는 라우트 없음)을
 * backend·ledger-api 와 같은 모양 `{timestamp, status, error, message}` 로 돌려준다.
 * board 는 이 모양의 message 를 화면에 보여 준다 (lib/backend.ts).
 *
 * 뒤 서비스가 보낸 오류 응답(400·404·409 …)은 여기를 거치지 않고 그대로 전달된다.
 */
@Component
@Order(-2) // 스프링 기본 오류 처리기(-1)보다 먼저
class GatewayErrorHandler(jsonMapper: JsonMapper) : WebExceptionHandler {

    private val log = LoggerFactory.getLogger(javaClass)
    private val json = jsonMapper

    override fun handle(exchange: ServerWebExchange, ex: Throwable): Mono<Void> {
        val response = exchange.response
        if (response.isCommitted) {
            return Mono.error(ex)
        }
        val (status, message) = describe(ex)
        if (status.is5xxServerError) {
            log.warn("{} {} -> {} ({})", exchange.request.method, exchange.request.path, status.value(), ex.toString())
        }
        val body = linkedMapOf(
            "timestamp" to Instant.now().toString(),
            "status" to status.value(),
            "error" to reason(status),
            "message" to message,
        )
        response.statusCode = status
        response.headers.contentType = MediaType.APPLICATION_JSON
        val buffer: DataBuffer = response.bufferFactory().wrap(json.writeValueAsBytes(body))
        return response.writeWith(Mono.just(buffer))
    }

    private fun describe(ex: Throwable): Pair<HttpStatusCode, String> {
        val cause = generateSequence(ex) { it.cause }
        return when {
            cause.any { it is ConnectException } ->
                HttpStatus.SERVICE_UNAVAILABLE to "서비스에 연결할 수 없습니다. 잠시 후 다시 시도하세요."
            cause.any { it is TimeoutException } ->
                HttpStatus.GATEWAY_TIMEOUT to "서비스가 제시간에 응답하지 않았습니다. 잠시 후 다시 시도하세요."
            ex is ResponseStatusException -> when (ex.statusCode.value()) {
                HttpStatus.NOT_FOUND.value() -> ex.statusCode to "요청한 API 를 찾을 수 없습니다."
                HttpStatus.GATEWAY_TIMEOUT.value() ->
                    ex.statusCode to "서비스가 제시간에 응답하지 않았습니다. 잠시 후 다시 시도하세요."
                HttpStatus.SERVICE_UNAVAILABLE.value() ->
                    ex.statusCode to "서비스에 연결할 수 없습니다. 잠시 후 다시 시도하세요."
                else -> ex.statusCode to (ex.reason ?: reason(ex.statusCode))
            }
            else -> HttpStatus.BAD_GATEWAY to "게이트웨이에서 요청을 전달하지 못했습니다."
        }
    }

    private fun reason(status: HttpStatusCode): String =
        HttpStatus.resolve(status.value())?.reasonPhrase ?: status.toString()
}
