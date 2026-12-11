package com.example.payment.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "payment.runtime")
public class PaymentRuntimeProperties {

  private long maxTransferMinor = 5_000_000L;

  private Duration lockWaitTimeout = Duration.ofSeconds(2);

  private Duration lockLeaseTtl = Duration.ofSeconds(10);

  private int bulkheadMaxConcurrentCalls = 32;

  private Duration bulkheadMaxWaitDuration = Duration.ofMillis(500);

  private int rateLimitForPeriod = 100;

  private Duration rateLimitRefreshPeriod = Duration.ofSeconds(1);

  private Duration rateLimitTimeoutDuration = Duration.ofMillis(200);

  public long getMaxTransferMinor() {
    return maxTransferMinor;
  }

  public void setMaxTransferMinor(long maxTransferMinor) {
    this.maxTransferMinor = maxTransferMinor;
  }

  public Duration getLockWaitTimeout() {
    return lockWaitTimeout;
  }

  public void setLockWaitTimeout(Duration lockWaitTimeout) {
    this.lockWaitTimeout = lockWaitTimeout;
  }

  public Duration getLockLeaseTtl() {
    return lockLeaseTtl;
  }

  public void setLockLeaseTtl(Duration lockLeaseTtl) {
    this.lockLeaseTtl = lockLeaseTtl;
  }

  public int getBulkheadMaxConcurrentCalls() {
    return bulkheadMaxConcurrentCalls;
  }

  public void setBulkheadMaxConcurrentCalls(int bulkheadMaxConcurrentCalls) {
    this.bulkheadMaxConcurrentCalls = bulkheadMaxConcurrentCalls;
  }

  public Duration getBulkheadMaxWaitDuration() {
    return bulkheadMaxWaitDuration;
  }

  public void setBulkheadMaxWaitDuration(Duration bulkheadMaxWaitDuration) {
    this.bulkheadMaxWaitDuration = bulkheadMaxWaitDuration;
  }

  public int getRateLimitForPeriod() {
    return rateLimitForPeriod;
  }

  public void setRateLimitForPeriod(int rateLimitForPeriod) {
    this.rateLimitForPeriod = rateLimitForPeriod;
  }

  public Duration getRateLimitRefreshPeriod() {
    return rateLimitRefreshPeriod;
  }

  public void setRateLimitRefreshPeriod(Duration rateLimitRefreshPeriod) {
    this.rateLimitRefreshPeriod = rateLimitRefreshPeriod;
  }

  public Duration getRateLimitTimeoutDuration() {
    return rateLimitTimeoutDuration;
  }

  public void setRateLimitTimeoutDuration(Duration rateLimitTimeoutDuration) {
    this.rateLimitTimeoutDuration = rateLimitTimeoutDuration;
  }
}
