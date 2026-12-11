package com.example.payment.idempotency;

import java.time.Duration;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("!test")
public class RedisIdempotencyStore implements IdempotencyStore {

  private final StringRedisTemplate redis;

  private final JsonMapper jsonMapper;

  private final Duration reserveTtl;

  private final Duration cacheTtl;

  public RedisIdempotencyStore(
      StringRedisTemplate redis,
      JsonMapper jsonMapper,
      @Value("${payment.idempotency.reserve-ttl:30s}") Duration reserveTtl,
      @Value("${payment.idempotency.cache-ttl:24h}") Duration cacheTtl) {
    this.redis = redis;
    this.jsonMapper = jsonMapper;
    this.reserveTtl = reserveTtl;
    this.cacheTtl = cacheTtl;
  }

  @Override
  public Reservation reserve(String key) {
    CachedResponse cached = read(key);
    if (cached != null) {
      return new Reservation.Completed(cached);
    }
    Boolean acquired = redis.opsForValue().setIfAbsent(reserveKey(key), "1", reserveTtl);
    if (Boolean.TRUE.equals(acquired)) {
      return new Reservation.Acquired();
    }
    cached = read(key);
    if (cached != null) {
      return new Reservation.Completed(cached);
    }
    return new Reservation.InProgress();
  }

  @Override
  public void remember(String key, CachedResponse response) {
    redis.opsForValue().set(resultKey(key), jsonMapper.writeValueAsString(response), cacheTtl);
    redis.delete(reserveKey(key));
  }

  @Override
  public void release(String key) {
    redis.delete(reserveKey(key));
  }

  private CachedResponse read(String key) {
    String json = redis.opsForValue().get(resultKey(key));
    if (json == null) {
      return null;
    }
    return jsonMapper.readValue(json, CachedResponse.class);
  }

  private static String reserveKey(String key) {
    return "payment:idem:reserve:" + key;
  }

  private static String resultKey(String key) {
    return "payment:idem:result:" + key;
  }
}
