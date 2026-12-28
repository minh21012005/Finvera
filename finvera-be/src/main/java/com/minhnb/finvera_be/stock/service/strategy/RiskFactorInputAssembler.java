package com.minhnb.finvera_be.stock.service.strategy;

import com.minhnb.finvera_be.market.domain.model.MarketTypes.DataStatus;
import com.minhnb.finvera_be.market.service.MarketReferenceDataService;
import com.minhnb.finvera_be.market.service.MarketReferenceDataService.RegimeAssessmentReference;
import com.minhnb.finvera_be.stock.domain.model.StockTypes.IndicatorComponent;
import com.minhnb.finvera_be.stock.domain.model.StockTypes.MetricApplicability;
import com.minhnb.finvera_be.stock.domain.screener.ScreenerV1.IndicatorSnapshot;
import com.minhnb.finvera_be.stock.domain.strategy.StrategySignalV1.RiskFactorInputs;
import com.minhnb.finvera_be.stock.domain.strategy.StrategySignalV1.RiskFactorInputs.MetricPoint;
import com.minhnb.finvera_be.stock.domain.technical.TechnicalIndicatorsV1;
import com.minhnb.finvera_be.stock.entity.EquityDailyBarEntity;
import com.minhnb.finvera_be.stock.entity.TechnicalIndicatorResultEntity;
import com.minhnb.finvera_be.stock.entity.TechnicalIndicatorValueEntity;
import com.minhnb.finvera_be.stock.repository.EquityDailyBarRepository;
import com.minhnb.finvera_be.stock.repository.TechnicalIndicatorResultRepository;
import com.minhnb.finvera_be.stock.repository.TechnicalIndicatorValueRepository;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Shared by {@link StrategySignalService} (single-stock view) and {@link
 * StrategyScanService} (universe scan) — both need the same six-factor raw
 * input assembly for a triggering candidate, only ever run for a strategy
 * that has already triggered (never for the full candidate universe), per
 * plan.md's ownership note that the trailing-250-session queries this class
 * issues are too costly to run against every scanned candidate.
 */
@Component
class RiskFactorInputAssembler {

    private static final int TRAILING_RISK_WINDOW = 250;
    private static final String INPUT_UNAVAILABLE = "INPUT_UNAVAILABLE";
    private static final String DAILY_STRATEGY_REGIME_BASIS = "EOD";

    private final MarketReferenceDataService referenceData;
    private final EquityDailyBarRepository dailyBars;
    private final TechnicalIndicatorResultRepository technicalResults;
    private final TechnicalIndicatorValueRepository technicalValues;

    RiskFactorInputAssembler(
            MarketReferenceDataService referenceData,
            EquityDailyBarRepository dailyBars,
            TechnicalIndicatorResultRepository technicalResults,
            TechnicalIndicatorValueRepository technicalValues) {
        this.referenceData = referenceData;
        this.dailyBars = dailyBars;
        this.technicalResults = technicalResults;
        this.technicalValues = technicalValues;
    }

    RiskContext build(UUID instrumentId, IndicatorSnapshot currentAtr14, IndicatorSnapshot currentRelativeVolume) {
        return buildAll(Map.of(instrumentId, new CurrentRiskSnapshots(currentAtr14, currentRelativeVolume)))
                .get(instrumentId);
    }

    /**
     * Cùng kết quả với {@link #build} cho từng mã, nhưng lấy dữ liệu bằng truy vấn bulk: lịch sử ATR,
     * 250 nến và giá trị chỉ báo cho mọi mã cùng lúc, regime đọc một lần. Dùng cho quét toàn thị trường
     * để tránh N+1 (mỗi mã khớp trước đây tốn 4 truy vấn).
     */
    Map<UUID, RiskContext> buildAll(Map<UUID, CurrentRiskSnapshots> snapshotsByInstrument) {
        if (snapshotsByInstrument.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = List.copyOf(snapshotsByInstrument.keySet());
        Map<UUID, List<TechnicalIndicatorResultEntity>> atrHistoryByInstrument = technicalResults
                .findLatestNCurrentByInstrumentIdInAndRuleVersionAndIndicatorCode(ids,
                        TechnicalIndicatorsV1.RULE_VERSION, "ATR14", TRAILING_RISK_WINDOW)
                .stream().collect(Collectors.groupingBy(TechnicalIndicatorResultEntity::getInstrumentId));
        List<UUID> atrResultIds = atrHistoryByInstrument.values().stream().flatMap(List::stream)
                .map(TechnicalIndicatorResultEntity::getId).toList();
        Map<UUID, List<TechnicalIndicatorValueEntity>> valuesByResult = atrResultIds.isEmpty() ? Map.of()
                : technicalValues.findByResultIdIn(atrResultIds).stream()
                        .collect(Collectors.groupingBy(TechnicalIndicatorValueEntity::getResultId));
        Map<UUID, List<EquityDailyBarEntity>> barsByInstrument = dailyBars
                .findLatestNCurrentByInstrumentIdIn(ids, TRAILING_RISK_WINDOW)
                .stream().collect(Collectors.groupingBy(EquityDailyBarEntity::getInstrumentId));
        Optional<RegimeAssessmentReference> regimeOpt =
                referenceData.findCurrentRegimeAssessment(DAILY_STRATEGY_REGIME_BASIS);

        Map<UUID, RiskContext> out = new HashMap<>();
        snapshotsByInstrument.forEach((instrumentId, snapshots) -> out.put(instrumentId, assemble(
                snapshots.atr14(), snapshots.relativeVolume(),
                atrHistoryByInstrument.getOrDefault(instrumentId, List.of()), valuesByResult,
                barsByInstrument.getOrDefault(instrumentId, List.of()), regimeOpt)));
        return out;
    }

    private static RiskContext assemble(IndicatorSnapshot currentAtr14, IndicatorSnapshot currentRelativeVolume,
            List<TechnicalIndicatorResultEntity> atrHistory, Map<UUID, List<TechnicalIndicatorValueEntity>> valuesByResult,
            List<EquityDailyBarEntity> barHistory, Optional<RegimeAssessmentReference> regimeOpt) {
        MetricPoint volatility = metricPointFromComponent(currentAtr14, IndicatorComponent.PERCENT_OF_CLOSE);
        MetricPoint atrValue = metricPointFromComponent(currentAtr14, IndicatorComponent.VALUE);
        MetricPoint trailingAtr = averageValueComponent(atrHistory, valuesByResult);

        MetricPoint highestClose = barHistory.isEmpty() ? MetricPoint.unavailable(INPUT_UNAVAILABLE)
                : barHistory.stream().map(EquityDailyBarEntity::getClosePrice)
                        .filter(java.util.Objects::nonNull)
                        .max(BigDecimal::compareTo)
                        .map(MetricPoint::of)
                        .orElseGet(() -> MetricPoint.unavailable(INPUT_UNAVAILABLE));

        MetricPoint liquidity = metricPointFromComponent(currentRelativeVolume, IndicatorComponent.VALUE);

        MetricPoint regime;
        UUID regimeAssessmentId = null;
        if (regimeOpt.isPresent() && regimeOpt.get().score() != null && isUsableRegime(regimeOpt.get().dataStatus())) {
            regime = MetricPoint.of(BigDecimal.valueOf(regimeOpt.get().score()));
            regimeAssessmentId = regimeOpt.get().id();
        } else {
            regime = MetricPoint.unavailable(regimeOpt.map(r -> r.dataStatus().name()).orElse("REGIME_UNAVAILABLE"));
        }

        return new RiskContext(
                new RiskFactorInputs(volatility, atrValue, trailingAtr, highestClose, liquidity, regime),
                regimeAssessmentId);
    }

    private static boolean isUsableRegime(DataStatus status) {
        return status == DataStatus.CURRENT || status == DataStatus.DELAYED || status == DataStatus.PARTIAL;
    }

    private static MetricPoint averageValueComponent(List<TechnicalIndicatorResultEntity> rows,
            Map<UUID, List<TechnicalIndicatorValueEntity>> valuesByResult) {
        if (rows.isEmpty()) {
            return MetricPoint.unavailable(INPUT_UNAVAILABLE);
        }
        List<BigDecimal> values = rows.stream()
                .flatMap(r -> valuesByResult.getOrDefault(r.getId(), List.of()).stream())
                .filter(v -> IndicatorComponent.VALUE.name().equals(v.getComponentCode()) && v.getValue() != null)
                .map(TechnicalIndicatorValueEntity::getValue)
                .toList();
        if (values.isEmpty()) {
            return MetricPoint.unavailable(INPUT_UNAVAILABLE);
        }
        BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal average = com.minhnb.finvera_be.stock.domain.model.DecimalMath.divide12(sum,
                BigDecimal.valueOf(values.size()));
        return MetricPoint.of(average);
    }

    private static MetricPoint metricPointFromComponent(IndicatorSnapshot snapshot, IndicatorComponent component) {
        if (snapshot == null || snapshot.applicability() != MetricApplicability.DEFINED) {
            return MetricPoint.unavailable(
                    snapshot == null || snapshot.qualityReason() == null ? INPUT_UNAVAILABLE
                            : snapshot.qualityReason());
        }
        BigDecimal value = snapshot.components().get(component);
        return value == null ? MetricPoint.unavailable(INPUT_UNAVAILABLE) : MetricPoint.of(value);
    }

    record RiskContext(RiskFactorInputs inputs, UUID regimeAssessmentId) {
    }

    record CurrentRiskSnapshots(IndicatorSnapshot atr14, IndicatorSnapshot relativeVolume) {
    }
}
