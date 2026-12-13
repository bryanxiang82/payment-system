package com.example.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.authentication.HttpStatusServerEntryPoint;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.http.HttpStatus;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

  @Bean
  SecurityWebFilterChain securityWebFilterChain(
      ServerHttpSecurity http,
      @Value("${keycloak.public-url}") String publicKeycloakUrl,
      @Value("${gateway.post-logout-redirect-uri}") String postLogoutRedirectUri) {
    return http
        .authorizeExchange(exchange -> exchange
            .pathMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                "/actuator/prometheus", "/actuator/metrics", "/actuator/metrics/**",
                "/", "/index.html", "/assets/**", "/favicon.ico", "/login/**", "/oauth2/**")
            .permitAll()
            .pathMatchers("/api/**", "/fallback/**").authenticated()
            .anyExchange().denyAll())
        .csrf(ServerHttpSecurity.CsrfSpec::disable)
        .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(
            new HttpStatusServerEntryPoint(HttpStatus.UNAUTHORIZED)))
        .oauth2Login(Customizer.withDefaults())
        .logout(logout -> logout.logoutSuccessHandler(
            new KeycloakLogoutSuccessHandler(publicKeycloakUrl, postLogoutRedirectUri)))
        .oauth2ResourceServer(resourceServer -> resourceServer.jwt(Customizer.withDefaults()))
        .build();
  }
}
