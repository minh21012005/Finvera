package com.minhnb.finvera_be.stock.repository;

import com.minhnb.finvera_be.stock.entity.EquityDailyBarEntity;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EquityDailyBarRepository extends JpaRepository<EquityDailyBarEntity, UUID> {

    String DEPRECATED_TCBS_STOCK_SOURCE = "TCBS_IFLASH_STOCK_DATA";

    /** Bản revision mới nhất đã tồn tại tại cutoff cho từng ngày; không dùng cờ is_current hiện tại. */
    @Query(value = """
            WITH ranked AS (
              SELECT b.*, ROW_NUMBER() OVER (PARTITION BY trading_date
                    ORDER BY accepted_at DESC, revision DESC, id DESC) rn
              FROM equity_daily_bar b
              WHERE instrument_id=:instrumentId AND trading_date BETWEEN :fromInclusive AND :toInclusive
                AND accepted_at<=:cutoff AND source<>'TCBS_IFLASH_STOCK_DATA'
            )
            SELECT id,instrument_id,ingestion_record_id,import_batch_id,trading_date,open_price,high_price,low_price,
                   close_price,reference_price,adjusted_close,adjustment_factor,adjustment_status,volume,value_vnd,
                   source,observed_at,accepted_at,revision,is_current,supersedes_id,quality_reason
            FROM ranked WHERE rn=1 ORDER BY trading_date
            """, nativeQuery=true)
    List<EquityDailyBarEntity> findHistoricalSnapshot(
            @Param("instrumentId") UUID instrumentId,@Param("fromInclusive") LocalDate fromInclusive,
            @Param("toInclusive") LocalDate toInclusive,@Param("cutoff") java.time.Instant cutoff);

    /**
     * Q-45: when the newest current bar of an instrument was accepted — a provider correction
     * (NBW 2026-07-02: 33,400 → 31,800) or a history backfill re-imports rows without adding a
     * newer trading date, and the technical warmup must notice that, not just new dates.
     */
    @Query("""
            select b.instrumentId, max(b.acceptedAt)
            from EquityDailyBarEntity b
            where b.current = true
              and b.instrumentId in :instrumentIds
            group by b.instrumentId
            """)
    List<Object[]> findLatestAcceptedAtByInstrumentIdIn(@Param("instrumentIds") Collection<UUID> instrumentIds);

    /**
     * ADR-0013 (Feature 021): marks every current bar of another source not-current where a current
     * bar from the primary source covers the same (instrument, trading date). A symbol or date the
     * primary source cannot serve keeps its old-source bar; nothing is deleted.
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = """
            update equity_daily_bar b set is_current = false, quality_reason = 'SOURCE_RETIRED'
            where b.is_current = true and b.source <> :primarySource
              and exists (select 1 from equity_daily_bar v
                          where v.instrument_id = b.instrument_id and v.trading_date = b.trading_date
                            and v.source = :primarySource and v.is_current = true)
            """, nativeQuery = true)
    int retireBarsNotFrom(@Param("primarySource") String primarySource);

    Optional<EquityDailyBarEntity> findFirstByInstrumentIdAndTradingDateAndSourceAndCurrentTrue(
            UUID instrumentId, LocalDate tradingDate, String source);

    List<EquityDailyBarEntity> findByInstrumentIdAndSourceAndCurrentTrueAndTradingDateBetweenOrderByTradingDateAsc(
            UUID instrumentId, String source, LocalDate fromInclusive, LocalDate toInclusive);

    Optional<EquityDailyBarEntity> findFirstByInstrumentIdAndSourceAndCurrentTrueOrderByTradingDateDesc(
            UUID instrumentId, String source);

    @Query("""
            select b from EquityDailyBarEntity b
            where b.instrumentId = :instrumentId
              and b.current = true
              and b.source <> 'TCBS_IFLASH_STOCK_DATA'
              and b.tradingDate between :fromInclusive and :toInclusive
            order by b.tradingDate asc
            """)
    List<EquityDailyBarEntity> findByInstrumentIdAndCurrentTrueAndTradingDateBetweenOrderByTradingDateAsc(
            @Param("instrumentId") UUID instrumentId,
            @Param("fromInclusive") LocalDate fromInclusive,
            @Param("toInclusive") LocalDate toInclusive);

    @Query(value = """
            SELECT id, instrument_id, ingestion_record_id, import_batch_id, trading_date, open_price,
                   high_price, low_price, close_price, reference_price, adjusted_close, adjustment_factor, adjustment_status,
                   volume, value_vnd, source, observed_at, accepted_at, revision, is_current, supersedes_id,
                   quality_reason
            FROM equity_daily_bar
            WHERE instrument_id = :instrumentId
              AND is_current = true
              AND source <> 'TCBS_IFLASH_STOCK_DATA'
            ORDER BY trading_date DESC, accepted_at DESC
            limit 1
            """, nativeQuery = true)
    Optional<EquityDailyBarEntity> findFirstByInstrumentIdAndCurrentTrueOrderByTradingDateDescAcceptedAtDesc(
            @Param("instrumentId") UUID instrumentId);

    @Query(value = """
            SELECT id, instrument_id, ingestion_record_id, import_batch_id, trading_date, open_price,
                   high_price, low_price, close_price, reference_price, adjusted_close, adjustment_factor, adjustment_status,
                   volume, value_vnd, source, observed_at, accepted_at, revision, is_current, supersedes_id,
                   quality_reason
            FROM equity_daily_bar
            WHERE instrument_id = :instrumentId
              AND is_current = true
              AND source <> 'TCBS_IFLASH_STOCK_DATA'
              AND trading_date < :beforeExclusive
            ORDER BY trading_date DESC
            limit 1
            """, nativeQuery = true)
    Optional<EquityDailyBarEntity> findFirstByInstrumentIdAndCurrentTrueAndTradingDateBeforeOrderByTradingDateDesc(
            @Param("instrumentId") UUID instrumentId,
            @Param("beforeExclusive") LocalDate beforeExclusive);

    long countByInstrumentId(UUID instrumentId);

    @Query("""
            select b from EquityDailyBarEntity b
            where b.instrumentId = :instrumentId
              and b.current = true
              and b.source <> 'TCBS_IFLASH_STOCK_DATA'
            order by b.tradingDate asc
            """)
    List<EquityDailyBarEntity> findByInstrumentIdAndCurrentTrueOrderByTradingDateAsc(
            @Param("instrumentId") UUID instrumentId);

    @Query(value = """
            SELECT id, instrument_id, ingestion_record_id, import_batch_id, trading_date, open_price,
                   high_price, low_price, close_price, reference_price, adjusted_close, adjustment_factor, adjustment_status,
                   volume, value_vnd, source, observed_at, accepted_at, revision, is_current, supersedes_id,
                   quality_reason
            FROM equity_daily_bar
            WHERE instrument_id = :instrumentId
              AND trading_date = :tradingDate
              AND is_current = true
              AND source LIKE :sourcePrefix
            ORDER BY accepted_at DESC
            limit 1
            """, nativeQuery = true)
    Optional<EquityDailyBarEntity> findLatestCurrentByInstrumentIdAndTradingDateAndSourcePrefix(
            @Param("instrumentId") UUID instrumentId,
            @Param("tradingDate") LocalDate tradingDate,
            @Param("sourcePrefix") String sourcePrefix);

    /**
     * Feature 003 research R-002: one bulk fetch covering both the "latest
     * session" fields (Price category) and the Breakout 21-session lookback
     * for every candidate in {@code instrumentIds} — the most recent
     * {@code maxBarsPerInstrument} current bars per instrument, regardless of
     * how long ago they were observed.
     *
     * <p>An earlier version of this query bounded the fetch by a fixed
     * calendar-day window ("last 90 days") instead of a per-instrument bar
     * count. That silently dropped a stock whose last accepted session was
     * older than the window from Price/Market filtering entirely — not
     * "excluded with a reason" (S-4), just invisible — which is exactly the
     * silent-drop behavior {@code screener-v1.md} S-4 forbids. A suspended or
     * thinly-traded stock's last accepted price is still a real fact Feature
     * 002's own stock detail page would show (with its true staleness
     * disclosed); the screener must be able to find it too. A native query
     * because JPQL has no per-group "top N" construct.
     *
     * <p>Top-N per instrument is read with {@code LATERAL ... LIMIT} over the partial index
     * {@code ix_equity_daily_bar_window (instrument_id, trading_date DESC) WHERE is_current}.
     * The former {@code ROW_NUMBER() OVER (PARTITION BY ...)} form sorted every current bar
     * of every instrument (1.8 M rows, ~4 s for the LISTED universe) to keep 21 per
     * instrument; the LATERAL form returns the identical row set (measured 2026-12-28:
     * 30,995 rows, 0 differences) in ~0.13 s.
     */
    default List<EquityDailyBarEntity> findLatestNCurrentByInstrumentIdIn(
            Collection<UUID> instrumentIds, int maxBarsPerInstrument) {
        if (instrumentIds == null || instrumentIds.isEmpty() || maxBarsPerInstrument <= 0) {
            return List.of();
        }
        return findLatestNCurrentByInstrumentIdInLateral(instrumentIds.toArray(UUID[]::new), maxBarsPerInstrument);
    }

    /** Chỉ gọi qua {@link #findLatestNCurrentByInstrumentIdIn}; tập id rỗng không hợp lệ ở đây. */
    @Query(value = """
            SELECT b.id, b.instrument_id, b.ingestion_record_id, b.import_batch_id, b.trading_date, b.open_price,
                   b.high_price, b.low_price, b.close_price, b.reference_price, b.adjusted_close,
                   b.adjustment_factor, b.adjustment_status, b.volume, b.value_vnd, b.source, b.observed_at,
                   b.accepted_at, b.revision, b.is_current, b.supersedes_id, b.quality_reason
            FROM (SELECT DISTINCT u.instrument_id
                  FROM unnest(CAST(:instrumentIds AS uuid[])) AS u(instrument_id)) i
            CROSS JOIN LATERAL (
                SELECT x.*
                FROM equity_daily_bar x
                WHERE x.instrument_id = i.instrument_id
                  AND x.is_current = true
                  AND x.source <> 'TCBS_IFLASH_STOCK_DATA'
                ORDER BY x.trading_date DESC
                LIMIT :maxBarsPerInstrument
            ) b
            ORDER BY b.instrument_id ASC, b.trading_date ASC
            """, nativeQuery = true)
    List<EquityDailyBarEntity> findLatestNCurrentByInstrumentIdInLateral(
            @Param("instrumentIds") UUID[] instrumentIds,
            @Param("maxBarsPerInstrument") int maxBarsPerInstrument);

    @Modifying
    @Query(value = """
            UPDATE equity_daily_bar current_bar
            SET supersedes_id = NULL
            WHERE current_bar.instrument_id = :instrumentId
              AND current_bar.source = :source
              AND current_bar.supersedes_id IN (
                  SELECT old_bar.id
                  FROM equity_daily_bar old_bar
                  WHERE old_bar.instrument_id = :instrumentId
                    AND old_bar.source = :source
                    AND old_bar.is_current = false
              )
            """, nativeQuery = true)
    int clearSupersededDailyBarLinks(
            @Param("instrumentId") UUID instrumentId,
            @Param("source") String source);

    @Modifying
    @Query(value = """
            DELETE FROM equity_daily_bar old_bar
            WHERE old_bar.instrument_id = :instrumentId
              AND old_bar.source = :source
              AND old_bar.is_current = false
              AND NOT EXISTS (
                  SELECT 1 FROM valuation_assessment_input input
                  WHERE input.daily_bar_id = old_bar.id
              )
              AND NOT EXISTS (
                  SELECT 1 FROM strategy_signal_input input
                  WHERE input.daily_bar_id = old_bar.id
              )
            """, nativeQuery = true)
    int deleteUnreferencedSupersededDailyBars(
            @Param("instrumentId") UUID instrumentId,
            @Param("source") String source);
}
