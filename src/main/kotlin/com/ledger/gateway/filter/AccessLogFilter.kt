package com.ledger.gateway.filter

import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.filter.GatewayFilterChain
import org.springframework.cloud.gateway.filter.GlobalFilter
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

/**
 * 모든 요청의 메서드·경로, 어느 서비스로 보냈는지(라우트), 응답 상태와 처리 시간을 남긴다.
 * (kotlin-msa gateway 의 GlobalLoggingFilter 를 줄인 것. 추적 ID 는 아직 없다)
 */
@Component
class AccessLogFilter : GlobalFilter, Ordered {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun filter(exchange: ServerWebExchange, chain: GatewayFilterChain): Mono<Void> {
        val start = System.nanoTime()
        return chain.filter(exchange).doFinally {
            val route = exchange.getAttribute<Route>(GATEWAY_ROUTE_ATTR)?.id ?: "-"
            val latencyMs = (System.nanoTime() - start) / 1_000_000
            log.info(
                "{} {} -> {} {} {}ms",
                exchange.request.method, exchange.request.uri.rawPath + (exchange.request.uri.rawQuery?.let { "?$it" } ?: ""),
                route, exchange.response.statusCode?.value(), latencyMs,
            )
        }
    }

    // 가장 먼저 실행해 전체 처리 시간을 잰다
    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE
}
