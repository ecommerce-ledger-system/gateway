package com.ledger.gateway.filter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

/**
 * 모든 요청의 메서드·경로, 어느 서비스로 보냈는지(라우트), 응답 상태와 처리 시간을 남긴다.
 * (kotlin-msa gateway 의 GlobalLoggingFilter 를 줄인 것. 추적 ID 는 아직 없다)
 */
@Component
public class AccessLogFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessLogFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long start = System.nanoTime();
        return chain.filter(exchange).doFinally(signal -> {
            Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            URI uri = exchange.getRequest().getURI();
            log.info("{} {} -> {} {} {}ms",
                    exchange.getRequest().getMethod(),
                    uri.getRawQuery() == null ? uri.getRawPath() : uri.getRawPath() + "?" + uri.getRawQuery(),
                    route == null ? "-" : route.getId(),
                    status == null ? null : status.value(),
                    (System.nanoTime() - start) / 1_000_000);
        });
    }

    /** 가장 먼저 실행해 전체 처리 시간을 잰다 */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
