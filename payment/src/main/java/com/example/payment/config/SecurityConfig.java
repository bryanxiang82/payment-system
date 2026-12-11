package com.example.payment.config;

import java.util.ArrayList;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

  @Bean
  @Order(1)
  SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {
    http
        .securityMatcher("/api/**")
        .authorizeHttpRequests(authorize -> authorize
            .requestMatchers(HttpMethod.POST, "/api/payments").hasAuthority("SCOPE_payment.write")
            .requestMatchers(HttpMethod.PATCH, "/api/admin/accounts/*/status").hasAuthority("SCOPE_payment.write")
            .requestMatchers(HttpMethod.GET, "/api/**").hasAuthority("SCOPE_payment.read")
            .anyRequest().denyAll())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(AbstractHttpConfigurer::disable)
        .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())));
    return http.build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain actuatorSecurityFilterChain(HttpSecurity http) throws Exception {
    http
        .securityMatcher("/actuator/**")
        .authorizeHttpRequests(authorize -> authorize
            .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                "/actuator/prometheus", "/actuator/metrics", "/actuator/metrics/**")
            .permitAll()
            .anyRequest().denyAll())
        .csrf(AbstractHttpConfigurer::disable);
    return http.build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain denyAllSecurityFilterChain(HttpSecurity http) throws Exception {
    http
        .authorizeHttpRequests(authorize -> authorize.anyRequest().denyAll())
        .csrf(AbstractHttpConfigurer::disable);
    return http.build();
  }

  private static Converter<Jwt, JwtAuthenticationToken> jwtAuthenticationConverter() {
    JwtGrantedAuthoritiesConverter scopeConverter = new JwtGrantedAuthoritiesConverter();
    return jwt -> {
      ArrayList<GrantedAuthority> authorities = new ArrayList<>(scopeConverter.convert(jwt));
      Object realmAccess = jwt.getClaim("realm_access");
      if (realmAccess instanceof Map<?, ?> access && access.get("roles") instanceof Iterable<?> roles) {
        for (Object role : roles) {
          if (role instanceof String name) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + name));
          }
        }
      }
      String username = jwt.getClaimAsString("preferred_username");
      return new JwtAuthenticationToken(jwt, authorities, username == null ? jwt.getSubject() : username);
    };
  }

}
