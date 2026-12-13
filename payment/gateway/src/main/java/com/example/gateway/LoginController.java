package com.example.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class LoginController {

  private final String indexHtml;

  public LoginController() {
    this.indexHtml = loadIndexHtml();
  }

  @GetMapping("/")
  @ResponseBody
  ResponseEntity<String> login(@AuthenticationPrincipal OAuth2User user) {
    if (user == null) {
      return ResponseEntity.status(HttpStatus.FOUND)
          .location(URI.create("/oauth2/authorization/payment-browser"))
          .build();
    }
    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_HTML)
        .body(indexHtml);
  }

  private static String loadIndexHtml() {
    ClassPathResource resource = new ClassPathResource("static/index.html");
    try (InputStream in = resource.getInputStream()) {
      return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
    }
    catch (IOException ex) {
      throw new IllegalStateException("Failed to load frontend SPA static/index.html from classpath", ex);
    }
  }
}
