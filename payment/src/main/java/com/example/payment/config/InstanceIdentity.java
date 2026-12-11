package com.example.payment.config;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class InstanceIdentity {

  private final String instanceId;

  public InstanceIdentity(
      @Value("${spring.application.name:payment-system}") String appName,
      @Value("${HOSTNAME:}") String configuredHost,
      @Value("${server.port:8080}") int port) {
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

  public String instanceId() {
    return instanceId;
  }
}
