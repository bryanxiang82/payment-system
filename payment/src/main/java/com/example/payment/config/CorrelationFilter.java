package com.example.payment.config;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class CorrelationFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";

  public static final String INSTANCE_HEADER = "X-Payment-Instance";

  private final InstanceIdentity instanceIdentity;

  public CorrelationFilter(InstanceIdentity instanceIdentity) {
    this.instanceIdentity = instanceIdentity;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String correlationId = request.getHeader(HEADER);
    if (correlationId == null || !correlationId.matches("[A-Za-z0-9_\\-.]{1,80}")) {
      correlationId = UUID.randomUUID().toString();
    }
    MDC.put("correlationId", correlationId);
    response.setHeader(HEADER, correlationId);
    response.setHeader(INSTANCE_HEADER, instanceIdentity.instanceId());
    try {
      filterChain.doFilter(request, response);
    }
    finally {
      MDC.remove("correlationId");
    }
  }
}
