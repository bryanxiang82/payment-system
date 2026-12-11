package com.example.gateway;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.server.WebFilterExchange;
import org.springframework.security.web.server.authentication.logout.ServerLogoutSuccessHandler;

import reactor.core.publisher.Mono;

final class KeycloakLogoutSuccessHandler implements ServerLogoutSuccessHandler {

  private final String endSessionEndpoint;

  private final String postLogoutRedirectUri;

  KeycloakLogoutSuccessHandler(String publicKeycloakUrl, String postLogoutRedirectUri) {
    this.endSessionEndpoint = publicKeycloakUrl + "/realms/payment/protocol/openid-connect/logout";
    this.postLogoutRedirectUri = postLogoutRedirectUri;
  }

  @Override
  public Mono<Void> onLogoutSuccess(WebFilterExchange exchange, Authentication authentication) {
    String location = postLogoutRedirectUri;
    if (authentication != null && authentication.getPrincipal() instanceof OidcUser user) {
      location = endSessionEndpoint
          + "?id_token_hint=" + encode(user.getIdToken().getTokenValue())
          + "&post_logout_redirect_uri=" + encode(postLogoutRedirectUri);
    }
    exchange.getExchange().getResponse().setStatusCode(HttpStatus.FOUND);
    exchange.getExchange().getResponse().getHeaders().setLocation(java.net.URI.create(location));
    return exchange.getExchange().getResponse().setComplete();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
