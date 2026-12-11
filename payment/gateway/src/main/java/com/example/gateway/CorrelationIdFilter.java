package com.example.gateway;

import java.util.UUID;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter implements WebFilter {

  private static final String HEADER = "X-Correlation-Id";

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    String correlationId = exchange.getRequest().getHeaders().getFirst(HEADER);
    if (correlationId == null || !correlationId.matches("[A-Za-z0-9_\\-.]{1,80}")) {
      correlationId = UUID.randomUUID().toString();
    }
    String resolvedCorrelationId = correlationId;
    ServerHttpRequest request = exchange.getRequest().mutate().header(HEADER, resolvedCorrelationId).build();
    exchange.getResponse().beforeCommit(() -> {
      exchange.getResponse().getHeaders().set(HEADER, resolvedCorrelationId);
      return Mono.empty();
    });
    return chain.filter(exchange.mutate().request(request).build());
  }
}
