package com.example.payment.resilience;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

import com.example.payment.PaymentException;
import com.example.payment.config.PaymentRuntimeProperties;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class PaymentResilienceGuard {

  public static final String PAYMENT_WRITE = "paymentWrite";

  public static final String KAFKA_OUTBOX = "kafkaOutbox";

  private final Bulkhead paymentBulkhead;

  private final RateLimiterRegistry rateLimiterRegistry;

  private volatile RateLimiter paymentRateLimiter;

  private final CircuitBreaker outboxCircuitBreaker;

  private final PaymentRuntimeProperties properties;

  private volatile int appliedBulkheadMaxConcurrentCalls;

  private volatile Duration appliedBulkheadMaxWaitDuration;

  private volatile int appliedRateLimitForPeriod;

  private volatile Duration appliedRateLimitRefreshPeriod;

  private volatile Duration appliedRateLimitTimeoutDuration;

  public PaymentResilienceGuard(PaymentRuntimeProperties properties, ObjectProvider<MeterRegistry> meterRegistries) {
    this.properties = properties;
    this.appliedBulkheadMaxConcurrentCalls = Math.max(1, properties.getBulkheadMaxConcurrentCalls());
    this.appliedBulkheadMaxWaitDuration = properties.getBulkheadMaxWaitDuration();
    BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
        .maxConcurrentCalls(this.appliedBulkheadMaxConcurrentCalls)
        .maxWaitDuration(this.appliedBulkheadMaxWaitDuration)
        .build();
    BulkheadRegistry bulkheadRegistry = BulkheadRegistry.of(bulkheadConfig);
    this.paymentBulkhead = bulkheadRegistry.bulkhead(PAYMENT_WRITE);

    this.appliedRateLimitForPeriod = Math.max(1, properties.getRateLimitForPeriod());
    this.appliedRateLimitRefreshPeriod = properties.getRateLimitRefreshPeriod();
    this.appliedRateLimitTimeoutDuration = properties.getRateLimitTimeoutDuration();
    RateLimiterConfig rateLimiterConfig = RateLimiterConfig.custom()
        .limitForPeriod(this.appliedRateLimitForPeriod)
        .limitRefreshPeriod(this.appliedRateLimitRefreshPeriod)
        .timeoutDuration(this.appliedRateLimitTimeoutDuration)
        .build();
    this.rateLimiterRegistry = RateLimiterRegistry.of(rateLimiterConfig);
    this.paymentRateLimiter = this.rateLimiterRegistry.rateLimiter(PAYMENT_WRITE);

    CircuitBreakerConfig outboxCbConfig = CircuitBreakerConfig.custom()
        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
        .slidingWindowSize(6)
        .minimumNumberOfCalls(3)
        .failureRateThreshold(50.0f)
        .waitDurationInOpenState(Duration.ofSeconds(15))
        .permittedNumberOfCallsInHalfOpenState(2)
        .build();
    CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(outboxCbConfig);
    this.outboxCircuitBreaker = circuitBreakerRegistry.circuitBreaker(KAFKA_OUTBOX);

    MeterRegistry meterRegistry = meterRegistries.getIfAvailable();
    if (meterRegistry != null) {
      TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheadRegistry).bindTo(meterRegistry);
      TaggedRateLimiterMetrics.ofRateLimiterRegistry(rateLimiterRegistry).bindTo(meterRegistry);
      TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakerRegistry).bindTo(meterRegistry);
    }
  }

  public <T> T executePaymentWrite(Supplier<T> action) {
    syncWithRuntimeProperties();
    if (!paymentRateLimiter.acquirePermission()) {
      throw new PaymentException.RateLimitExceeded();
    }
    try {
      return Bulkhead.decorateSupplier(paymentBulkhead, action).get();
    }
    catch (BulkheadFullException ex) {
      throw new PaymentException.BulkheadFull();
    }
    catch (RequestNotPermitted ex) {
      throw new PaymentException.RateLimitExceeded();
    }
  }

  public synchronized void syncWithRuntimeProperties() {
    int desiredMaxCalls = Math.max(1, properties.getBulkheadMaxConcurrentCalls());
    Duration desiredMaxWait = properties.getBulkheadMaxWaitDuration();
    if (desiredMaxCalls != appliedBulkheadMaxConcurrentCalls
        || !desiredMaxWait.equals(appliedBulkheadMaxWaitDuration)) {
      paymentBulkhead.changeConfig(BulkheadConfig.custom()
          .maxConcurrentCalls(desiredMaxCalls)
          .maxWaitDuration(desiredMaxWait)
          .build());
      appliedBulkheadMaxConcurrentCalls = desiredMaxCalls;
      appliedBulkheadMaxWaitDuration = desiredMaxWait;
    }

    int desiredLimitForPeriod = Math.max(1, properties.getRateLimitForPeriod());
    Duration desiredRefreshPeriod = properties.getRateLimitRefreshPeriod();
    Duration desiredTimeout = properties.getRateLimitTimeoutDuration();
    if (desiredLimitForPeriod != appliedRateLimitForPeriod
        || !desiredRefreshPeriod.equals(appliedRateLimitRefreshPeriod)
        || !desiredTimeout.equals(appliedRateLimitTimeoutDuration)) {
      RateLimiterConfig updatedConfig = RateLimiterConfig.custom()
          .limitForPeriod(desiredLimitForPeriod)
          .limitRefreshPeriod(desiredRefreshPeriod)
          .timeoutDuration(desiredTimeout)
          .build();
      RateLimiter replacement = RateLimiter.of(PAYMENT_WRITE, updatedConfig);
      rateLimiterRegistry.replace(PAYMENT_WRITE, replacement);
      paymentRateLimiter = replacement;
      appliedRateLimitForPeriod = desiredLimitForPeriod;
      appliedRateLimitRefreshPeriod = desiredRefreshPeriod;
      appliedRateLimitTimeoutDuration = desiredTimeout;
    }
  }

  public boolean isOutboxCircuitOpen() {
    CircuitBreaker.State state = outboxCircuitBreaker.getState();
    return state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN;
  }

  public void executeOutboxSend(Callable<Void> sendAction) throws Exception {
    try {
      outboxCircuitBreaker.executeCallable(sendAction);
    }
    catch (CallNotPermittedException ex) {
      throw ex;
    }
  }

  public ResilienceSnapshot snapshot() {
    syncWithRuntimeProperties();
    Bulkhead.Metrics bh = paymentBulkhead.getMetrics();
    RateLimiter.Metrics rl = paymentRateLimiter.getMetrics();
    CircuitBreaker.Metrics cb = outboxCircuitBreaker.getMetrics();
    return new ResilienceSnapshot(
        outboxCircuitBreaker.getState().name(),
        cb.getFailureRate(),
        cb.getNumberOfBufferedCalls(),
        bh.getAvailableConcurrentCalls(),
        bh.getMaxAllowedConcurrentCalls(),
        rl.getAvailablePermissions(),
        rl.getNumberOfWaitingThreads());
  }

  public record ResilienceSnapshot(
      String outboxCircuitState,
      float outboxFailureRate,
      int outboxBufferedCalls,
      int bulkheadAvailableConcurrentCalls,
      int bulkheadMaxConcurrentCalls,
      int rateLimiterAvailablePermissions,
      int rateLimiterWaitingThreads) {
  }
}
