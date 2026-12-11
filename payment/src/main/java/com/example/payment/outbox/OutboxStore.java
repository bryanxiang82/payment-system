package com.example.payment.outbox;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxStore {

  private final JdbcTemplate jdbc;

  public OutboxStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public List<OutboxRow> claim(int limit, Instant staleBefore) {
    List<OutboxRow> rows = jdbc.query("""
        SELECT id, partition_key, payload
        FROM outbox_event
        WHERE status = 'PENDING'
           OR (status = 'PUBLISHING' AND claimed_at < ?)
        ORDER BY created_at
        LIMIT ?
        FOR UPDATE SKIP LOCKED
        """, (rs, rowNum) -> new OutboxRow(
        UUID.fromString(rs.getString("id")),
        rs.getString("partition_key"),
        rs.getString("payload")), Timestamp.from(staleBefore), limit);
    Instant claimedAt = Instant.now();
    for (OutboxRow row : rows) {
      jdbc.update("""
          UPDATE outbox_event
          SET status = 'PUBLISHING', claimed_at = ?
          WHERE id = ?
          """, Timestamp.from(claimedAt), row.id().toString());
    }
    return rows;
  }

  @Transactional
  public void markPublished(UUID id) {
    jdbc.update("""
        UPDATE outbox_event
        SET status = 'PUBLISHED', published_at = ?
        WHERE id = ?
        """, Timestamp.from(Instant.now()), id.toString());
  }

  @Transactional
  public void releaseClaim(UUID id) {
    jdbc.update("""
        UPDATE outbox_event
        SET status = 'PENDING', claimed_at = NULL
        WHERE id = ? AND status = 'PUBLISHING'
        """, id.toString());
  }

  public record OutboxRow(UUID id, String partitionKey, String payload) {
  }
}
