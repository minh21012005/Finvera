package com.minhnb.finvera_be.stock.repository;

import com.minhnb.finvera_be.stock.domain.model.StockTypes.IndicatorCode;
import com.minhnb.finvera_be.stock.entity.TechnicalIndicatorResultEntity;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TechnicalIndicatorResultRepository extends JpaRepository<TechnicalIndicatorResultEntity, UUID> {

    /** Revision chỉ báo mới nhất đã tính tại cutoff cho từng (ngày, mã chỉ báo). */
    @Query(value="""
            WITH ranked AS (
              SELECT r.*, ROW_NUMBER() OVER (PARTITION BY as_of_trading_date,indicator_code
                    ORDER BY calculated_at DESC,id DESC) rn
              FROM technical_indicator_result r
              WHERE instrument_id=:instrumentId AND rule_version=:ruleVersion
                AND as_of_trading_date BETWEEN :fromInclusive AND :toInclusive AND calculated_at<=:cutoff
            )
            SELECT id,instrument_id,indicator_code,rule_version,as_of_trading_date,window_start_date,window_end_date,
                   input_bar_count,input_set_hash,adjustment_status,data_status,quality_reason,calculated_at,is_current,supersedes_id
            FROM ranked WHERE rn=1 ORDER BY as_of_trading_date,indicator_code
            """,nativeQuery=true)
    List<TechnicalIndicatorResultEntity> findHistoricalSnapshot(@Param("instrumentId") UUID instrumentId,
            @Param("ruleVersion") String ruleVersion,@Param("fromInclusive") LocalDate fromInclusive,
            @Param("toInclusive") LocalDate toInclusive,@Param("cutoff") java.time.Instant cutoff);

    Optional<TechnicalIndicatorResultEntity> findFirstByInstrumentIdAndIndicatorCodeAndAsOfTradingDateAndRuleVersionAndCurrentTrue(
            UUID instrumentId, String indicatorCode, LocalDate asOfTradingDate, String ruleVersion);

    List<TechnicalIndicatorResultEntity> findByInstrumentIdAndRuleVersionAndAsOfTradingDateAndCurrentTrue(
            UUID instrumentId, String ruleVersion, LocalDate asOfTradingDate);

    /**
     * Every current row for every instrument in {@code instrumentIds}, used only to find each
     * instrument's own latest already-computed {@code as_of_trading_date} in bulk ({@code
     * TechnicalIndicatorWarmupService}'s gap backfill) -- deliberately returns full rows rather
     * than a MAX(...) projection so the caller stays in typed entity land instead of dealing with
     * a native-query column-type mapping for a bulk operation that only runs occasionally.
     */
    List<TechnicalIndicatorResultEntity> findByInstrumentIdInAndRuleVersionAndCurrentTrue(
            Collection<UUID> instrumentIds, String ruleVersion);

    /**
     * Feature 003 research R-002: the latest current row per (instrument,
     * indicator) for the given rule version, across every candidate in
     * {@code instrumentIds}, in one bulk query. {@code current} scopes a
     * partial-unique index per {@code (instrument, indicator, as_of_trading_date,
     * rule_version)} (data-model.md), so more than one current row can exist
     * per instrument/indicator across historical as-of dates; this query
     * picks the one with the greatest {@code as_of_trading_date}.
     */
    @Query("""
            SELECT t FROM TechnicalIndicatorResultEntity t
            WHERE t.instrumentId IN :instrumentIds
              AND t.ruleVersion = :ruleVersion
              AND t.current = true
              AND t.asOfTradingDate = (
                  SELECT MAX(t2.asOfTradingDate) FROM TechnicalIndicatorResultEntity t2
                  WHERE t2.instrumentId = t.instrumentId
                    AND t2.indicatorCode = t.indicatorCode
                    AND t2.ruleVersion = t.ruleVersion
                    AND t2.current = true
              )
            """)
    List<TechnicalIndicatorResultEntity> findLatestCurrentByInstrumentIdInAndRuleVersion(
            @Param("instrumentIds") Collection<UUID> instrumentIds, @Param("ruleVersion") String ruleVersion);

    /**
     * Feature 004 research R-002/T006: the latest {@code maxRowsPerGroup}
     * current rows per (instrument, indicator) for the given rule version, in
     * one bulk query — used for the "current + immediately preceding trading
     * date" pair the three crossing strategies need ({@code maxRowsPerGroup =
     * 2}). Same {@code ROW_NUMBER() OVER (PARTITION BY ...)} technique as
     * {@code EquityDailyBarRepository.findLatestNCurrentByInstrumentIdIn}
     * (Feature 003).
     *
     * <p>Read with {@code LATERAL ... LIMIT} per (instrument, indicator code) over the partial
     * index {@code uq_technical_indicator_result_current}. The indicator codes are the
     * {@link IndicatorCode} values, which are exactly the codes this rule version persists;
     * every consumer parses rows into that enum. The former window-function form sorted all
     * 1.0 M current rows (~4.2 s); this form returns the identical row set (measured
     * 2026-12-28: 26,568 rows, 0 differences) in ~0.3 s.
     */
    default List<TechnicalIndicatorResultEntity> findLatestNCurrentByInstrumentIdInAndRuleVersion(
            Collection<UUID> instrumentIds, String ruleVersion, int maxRowsPerGroup) {
        if (instrumentIds == null || instrumentIds.isEmpty() || maxRowsPerGroup <= 0) {
            return List.of();
        }
        String[] codes = Arrays.stream(IndicatorCode.values()).map(Enum::name).toArray(String[]::new);
        return findLatestNCurrentByInstrumentIdInAndRuleVersionLateral(instrumentIds.toArray(UUID[]::new), codes, ruleVersion,
                maxRowsPerGroup);
    }

    /** Chỉ gọi qua {@link #findLatestNCurrentByInstrumentIdInAndRuleVersion}; tập rỗng không hợp lệ ở đây. */
    @Query(value = """
            SELECT r.id, r.instrument_id, r.indicator_code, r.rule_version, r.as_of_trading_date,
                   r.window_start_date, r.window_end_date, r.input_bar_count, r.input_set_hash,
                   r.adjustment_status, r.data_status, r.quality_reason, r.calculated_at, r.is_current,
                   r.supersedes_id
            FROM (SELECT DISTINCT u.instrument_id
                  FROM unnest(CAST(:instrumentIds AS uuid[])) AS u(instrument_id)) i
            CROSS JOIN (SELECT DISTINCT c.code
                        FROM unnest(CAST(:indicatorCodes AS varchar[])) AS c(code)) k
            CROSS JOIN LATERAL (
                SELECT x.*
                FROM technical_indicator_result x
                WHERE x.instrument_id = i.instrument_id
                  AND x.indicator_code = k.code
                  AND x.rule_version = :ruleVersion
                  AND x.is_current = true
                ORDER BY x.as_of_trading_date DESC
                LIMIT :maxRowsPerGroup
            ) r
            ORDER BY r.instrument_id ASC, r.indicator_code ASC, r.as_of_trading_date DESC
            """, nativeQuery = true)
    List<TechnicalIndicatorResultEntity> findLatestNCurrentByInstrumentIdInAndRuleVersionLateral(
            @Param("instrumentIds") UUID[] instrumentIds,
            @Param("indicatorCodes") String[] indicatorCodes,
            @Param("ruleVersion") String ruleVersion,
            @Param("maxRowsPerGroup") int maxRowsPerGroup);

    /**
     * Feature 004 research R-004/T006: the trailing {@code maxRowsPerInstrument}
     * current rows for exactly one indicator (the ATR risk factor's own
     * trailing-250-session average) across every instrument in
     * {@code instrumentIds}, filtered at the database rather than fetching
     * every indicator — only called for the (typically small) set of
     * instruments a strategy has actually triggered on, per plan.md's
     * ownership note that risk-factor fetches happen after a trigger, not for
     * every scanned candidate.
     */
    @Query(value = """
            WITH ranked AS (
                SELECT r.*, ROW_NUMBER() OVER (
                    PARTITION BY r.instrument_id ORDER BY r.as_of_trading_date DESC
                ) AS rn
                FROM technical_indicator_result r
                WHERE r.instrument_id IN (:instrumentIds)
                  AND r.rule_version = :ruleVersion
                  AND r.indicator_code = :indicatorCode
                  AND r.is_current = true
            )
            SELECT id, instrument_id, indicator_code, rule_version, as_of_trading_date, window_start_date,
                   window_end_date, input_bar_count, input_set_hash, adjustment_status, data_status,
                   quality_reason, calculated_at, is_current, supersedes_id
            FROM ranked
            WHERE rn <= :maxRowsPerInstrument
            ORDER BY instrument_id ASC, as_of_trading_date DESC
            """, nativeQuery = true)
    List<TechnicalIndicatorResultEntity> findLatestNCurrentByInstrumentIdInAndRuleVersionAndIndicatorCode(
            @Param("instrumentIds") Collection<UUID> instrumentIds, @Param("ruleVersion") String ruleVersion,
            @Param("indicatorCode") String indicatorCode, @Param("maxRowsPerInstrument") int maxRowsPerInstrument);
}
