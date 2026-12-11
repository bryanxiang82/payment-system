package com.example.notification;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class CorrelationFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";

  public static final String INSTANCE_HEADER = "X-Notification-Instance";

  private final String instanceId;

  public CorrelationFilter(
      @Value("${spring.application.name:payment-notification}") String appName,
      @Value("${HOSTNAME:}") String configuredHost,
      @Value("${server.port:8082}") int port) {
    String host = configuredHost;
    if (host == null || host.isBlank()) {
      try {
        host = InetAddress.getLocalHost().getHostName();
      }
      catch (UnknownHostException ex) {
        host = "local";
      }
    }
    this.instanceId = appName + "@" + host + ":" + port;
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
    response.setHeader(INSTANCE_HEADER, instanceId);
    try {
      filterChain.doFilter(request, response);
    }
    finally {
      MDC.remove("correlationId");
    }
  }
}
