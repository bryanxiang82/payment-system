package com.example.notification;

import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
@ConditionalOnProperty(prefix = "notification.consumer", name = "enabled", havingValue = "true")
public class KafkaConsumerConfig {

  @Bean
  CommonErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> kafkaOperations) {
    DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
        kafkaOperations,
        (record, ex) -> new TopicPartition(record.topic() + ".dlt", record.partition()));
    return new DefaultErrorHandler(recoverer, new FixedBackOff(1_000L, 2L));
  }
}
