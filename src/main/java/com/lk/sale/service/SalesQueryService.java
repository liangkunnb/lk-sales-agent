package com.lk.sale.service;

import cn.dev33.satoken.exception.NotLoginException;
import com.lk.sale.dto.MonthlyTrendDTO;
import com.lk.sale.dto.OrderLineDTO;
import com.lk.sale.dto.OrderQueryResult;
import com.lk.sale.dto.ProductSalesDTO;
import com.lk.sale.dto.RegionSalesDTO;
import com.lk.sale.dto.RepSalesDTO;
import com.lk.sale.entity.Product;
import com.lk.sale.entity.SalesOrder;
import com.lk.sale.entity.SalesRegion;
import com.lk.sale.entity.SalesRep;
import com.lk.sale.repository.ProductRepository;
import com.lk.sale.repository.SalesOrderRepository;
import com.lk.sale.repository.SalesRegionRepository;
import com.lk.sale.repository.SalesRepRepository;
import com.lk.sale.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class SalesQueryService {

    private final SalesOrderRepository orderRepository;
    private final SalesRepRepository repRepository;
    private final ProductRepository productRepository;
    private final SalesRegionRepository regionRepository;

    private static final String ROLE_REP = "SALES_REP";
    private static final String ROLE_MANAGER = "SALES_MANAGER";

    /**
     * 行级权限收敛（大区维度）：SALES_REP / SALES_MANAGER 强制回本辖区，
     * 忽略调用方传入的 regionId；SALES_DIRECTOR 或未登录（测试直调）保留传入值。
     */
    private Long scopeRegionId(Long regionId) {
        UserContext.UserInfo u = UserContext.get();
        if (u == null) return regionId;
        if (ROLE_REP.equals(u.role()) || ROLE_MANAGER.equals(u.role())) {
            return u.regionId();
        }
        return regionId;
    }

    /**
     * 行级权限收敛（销售员维度）：SALES_REP 只能查自己，强制回本人 repId；
     * 其余角色保留传入值（null 表示不按销售员过滤）。
     */
    private Long scopeRepId(Long repId) {
        UserContext.UserInfo u = UserContext.get();
        if (u == null) return repId;
        if (ROLE_REP.equals(u.role())) return u.repId();
        return repId;
    }

    // ============================================================
    // 基础查询
    // ============================================================

    /**
     * 查询指定时段的订单列表
     * 权限过滤由调用方（工具层）传入 regionId / repId 参数决定
     */
    public List<SalesOrder> queryOrders(Long repId, Long regionId,
                                        LocalDate start, LocalDate end) {

        UserContext.UserInfo currentUser = UserContext.get();
        if (currentUser != null) {
            if ("SALES_REP" .equals(currentUser.role())) {
                // 普通销售员只能查自己的订单
                repId = currentUser.repId();
            } else if ("SALES_MANAGER" .equals(currentUser.role())) {
                // 主管只能查本大区（若传入的 regionId 不是自己管辖的大区，强制覆盖）
                if (regionId == null || !regionId.equals(currentUser.regionId())) {
                    regionId = currentUser.regionId();
                }
            }
        }

        if (repId != null) {
            return orderRepository.findByRepIdAndOrderDateBetween(repId, start, end);
        }
        if (regionId != null) {
            return orderRepository.findByRegionIdAndOrderDateBetween(regionId, start, end);
        }
        // 全量查询（只有 SALES_DIRECTOR 角色会走到这里）
        return orderRepository.findAll().stream()
                .filter(o -> !o.getOrderDate().isBefore(start) && !o.getOrderDate().isAfter(end))
                .collect(Collectors.toList());
    }

    /**
     * 替代 queryOrders：JOIN 销售员和大区，按名称过滤，并在 SQL 里按 limit 截断。
     * regionName / repName 为空表示不按该项过滤。
     */
    public OrderQueryResult queryOrdersJoined(String regionName, String repName,
                                              LocalDate start, LocalDate end, int limit) {
        int size = limit <= 0 ? 20 : Math.min(limit, 50);
        String region = blankToNull(regionName);
        String rep = blankToNull(repName);
        List<Object[]> rows = orderRepository.findOrdersJoined(
                region, rep, start, end, PageRequest.of(0, size));
        long total = rows.isEmpty() ? 0 : ((Number) rows.get(0)[6]).longValue();
        List<OrderLineDTO> lines = rows.stream().map(this::toOrderLine).toList();
        return new OrderQueryResult(total, lines);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private OrderLineDTO toOrderLine(Object[] row) {
        return new OrderLineDTO(
                (String) row[0],
                toLocalDate(row[1]),
                (String) row[2],
                (String) row[3],
                new BigDecimal(row[4].toString()),
                (String) row[5]);
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof Date date) {
            return date.toLocalDate();
        }
        return LocalDate.parse(value.toString());
    }

    /**
     * 查询总销售额
     */
    public BigDecimal queryTotalAmount(Long regionId, LocalDate start, LocalDate end) {
        UserContext.UserInfo u = UserContext.get();
        if (u != null && ROLE_REP.equals(u.role())) {
            return orderRepository.sumAmountByRep(u.repId(), start, end);
        }
        Long effectiveRegion = scopeRegionId(regionId);
        if (effectiveRegion != null) {
            return orderRepository.sumAmountByRegion(effectiveRegion, start, end);
        }
        return orderRepository.findAll().stream()
                .filter(o -> o.getStatus().equals("COMPLETED"))
                .filter(o -> !o.getOrderDate().isBefore(start) && !o.getOrderDate().isAfter(end))
                .map(SalesOrder::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 销售员业绩排名（带姓名、大区信息）
     */
    @Cacheable(value = "rep-ranking",
            key = "#start.toString() + '_' + #end.toString() + '_' + #topN + '_' + (#regionId == null ? 'all' : #regionId.toString()) + '_' + T(com.lk.sale.security.UserContext).scopeKey()")
    public List<RepSalesDTO> queryRepRanking(LocalDate start, LocalDate end, int topN, Long regionId) {
        Long effectiveRegion = scopeRegionId(regionId);
        Long effectiveRep = scopeRepId(null);
        List<Object[]> raw = orderRepository.findRepRanking(start, end, effectiveRegion, effectiveRep);

        // 批量查询销售员信息，避免 N+1
        Map<Long, SalesRep> repMap = repRepository.findAll().stream()
                .collect(Collectors.toMap(SalesRep::getId, r -> r));
        Map<Long, String> regionNameMap = regionRepository.findAll().stream()
                .collect(Collectors.toMap(SalesRegion::getId, SalesRegion::getName));

        List<RepSalesDTO> result = new ArrayList<>();
        for (Object[] row : raw) {
            Long repId = ((Number) row[0]).longValue();
            BigDecimal total = new BigDecimal(row[1].toString());
            SalesRep rep = repMap.get(repId);
            if (rep == null) continue;

            String regionName = regionNameMap.getOrDefault(rep.getRegionId(), "未知");
            // 这里 orderCount 需要单独查，简化处理用 0
            result.add(new RepSalesDTO(repId, rep.getName(), rep.getRegionId(),
                    regionName, total, 0));

            if (result.size() >= topN) break;
        }
        return result;
    }

    /**
     * 销售员业绩排名（带姓名、大区信息）
     */
    public List<RepSalesDTO> queryRepRankingNew(LocalDate start, LocalDate end, int topN) {
        List<Object[]> raw = orderRepository.findRegionRankingNew(
                start, end, PageRequest.of(0, Math.max(topN, 1)));

        return raw.stream()
                .map(row -> new RepSalesDTO(
                        ((Number) row[0]).longValue(),
                        (String) row[1],
                        ((Number) row[2]).longValue(),
                        (String) row[3],
                        new BigDecimal(row[4].toString()),
                        ((Number) row[5]).intValue()))
                .toList();
    }

    /**
     * 大区业绩排名
     */
    @Cacheable(value = "region-ranking",
            key = "#start.toString() + '_' + #end.toString() + '_' + T(com.lk.sale.security.UserContext).scopeKey()")
    public List<RegionSalesDTO> queryRegionRanking(LocalDate start, LocalDate end) {
        Long effectiveRegion = scopeRegionId(null);
        List<Object[]> raw = orderRepository.findRegionRanking(start, end, effectiveRegion);
        Map<Long, String> regionNameMap = regionRepository.findAll().stream()
                .collect(Collectors.toMap(SalesRegion::getId, SalesRegion::getName));

        return raw.stream().map(row -> {
            Long regionId = ((Number) row[0]).longValue();
            BigDecimal total = new BigDecimal(row[1].toString());
            String regionName = regionNameMap.getOrDefault(regionId, "未知");
            return new RegionSalesDTO(regionId, regionName, total, 0, BigDecimal.ZERO);
        }).collect(Collectors.toList());
    }

    /**
     * 大区业绩排名（JOIN 一次查出名称、订单数、利润）
     */
    public List<RegionSalesDTO> queryRegionRankingNew(LocalDate start, LocalDate end) {
        return orderRepository.findRegionRankingJoined(start, end).stream()
                .map(row -> new RegionSalesDTO(
                        ((Number) row[0]).longValue(),
                        (String) row[1],
                        new BigDecimal(row[2].toString()),
                        ((Number) row[3]).intValue(),
                        new BigDecimal(row[4].toString())))
                .toList();
    }

    /**
     * 产品销售排名（JOIN 一次查出 SKU/名称/类目）
     */
    public List<ProductSalesDTO> queryProductRanking(LocalDate start, LocalDate end, int topN) {
        Long effectiveRegion = scopeRegionId(null);
        Long effectiveRep = scopeRepId(null);
        List<Object[]> raw = orderRepository.findProductRanking(start, end, effectiveRegion, effectiveRep);
        Map<Long, Product> productMap = productRepository.findAll().stream()
                .collect(Collectors.toMap(Product::getId, p -> p));

        List<ProductSalesDTO> result = new ArrayList<>();
        for (Object[] row : raw) {
            Long productId = ((Number) row[0]).longValue();
            BigDecimal total = new BigDecimal(row[1].toString());
            Integer qty = ((Number) row[2]).intValue();
            Product p = productMap.get(productId);
            if (p == null) continue;
            result.add(new ProductSalesDTO(productId, p.getSkuCode(), p.getName(),
                    p.getCategory(), total, qty));
            if (result.size() >= topN) break;
        }
        return result;
    }

    /**
     * 产品销售排名（JOIN 一次查出 SKU/名称/类目）
     */
    public List<ProductSalesDTO> queryProductRankingNew(LocalDate start, LocalDate end, int topN) {
        return orderRepository.findProductRankingJoined(
                        start, end, PageRequest.of(0, Math.max(topN, 1)))
                .stream()
                .map(row -> new ProductSalesDTO(
                        ((Number) row[0]).longValue(),
                        (String) row[1],
                        (String) row[2],
                        (String) row[3],
                        new BigDecimal(row[4].toString()),
                        ((Number) row[5]).intValue()))
                .toList();
    }

    // ============================================================
    // 趋势分析
    // ============================================================

    /**
     * 月度趋势数据（近 N 个月）
     */
    @Cacheable(value = "monthly-trend",
            key = "(#regionId == null ? 'all' : #regionId.toString()) + '_' + #months + '_' + T(com.lk.sale.security.UserContext).scopeKey()")
    public List<MonthlyTrendDTO> queryMonthlyTrend(Long regionId, int months) {
        LocalDate end = LocalDate.now();
        LocalDate start = end.minusMonths(months).withDayOfMonth(1);

        Long effectiveRegion = scopeRegionId(regionId);
        Long effectiveRep = scopeRepId(null);
        List<Object[]> raw = orderRepository.findMonthlyTrend(effectiveRegion, effectiveRep, start, end);
        return raw.stream().map(row -> new MonthlyTrendDTO(
                row[0].toString(),
                new BigDecimal(row[1].toString()),
                ((Number) row[2]).intValue()
        )).collect(Collectors.toList());
    }


    /**
     * 计算环比增长率（当期 vs 上期）
     */
    public BigDecimal calcGrowthRate(BigDecimal current, BigDecimal previous) {
        if (previous == null || previous.compareTo(BigDecimal.ZERO) == 0) {
            return null; // 上期为零，无法计算
        }
        return current.subtract(previous)
                .divide(previous, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.HALF_UP);
    }

    // ============================================================
    // 异常检测辅助
    // ============================================================

    /**
     * 查询产品最后一次出单日期
     */
    public LocalDate queryLastOrderDate(Long productId) {
        return orderRepository.findLastOrderDateByProduct(productId);
    }


    /**
     * 查询大区在指定时段内的订单数
     */
    public Long queryOrderCount(Long regionId, LocalDate start, LocalDate end) {
        return orderRepository.countCompletedByRegion(scopeRegionId(regionId), start, end);
    }

    /**
     * 查询所有销售员退单率
     */
    public List<Object[]> queryRefundRates(LocalDate start, LocalDate end) {
        Long effectiveRegion = scopeRegionId(null);
        Long effectiveRep = scopeRepId(null);
        return orderRepository.findRefundRateByRep(start, end, effectiveRegion, effectiveRep);
    }


    // ============================================================
    // 辅助查询（名称解析）
    // ============================================================

    public String getRepName(Long repId) {
        return repRepository.findById(repId)
                .map(SalesRep::getName)
                .orElse("未知销售员");
    }

    public String getRegionName(Long regionId) {
        return regionRepository.findById(regionId)
                .map(SalesRegion::getName)
                .orElse("未知大区");
    }

    @Cacheable(value = "region-meta", key = "#regionName")
    public Long getRegionIdByName(String regionName) {
        return regionRepository.findByName(regionName)
                .map(SalesRegion::getId)
                .orElse(null);
    }

    public Long getRepIdByName(String repName) {
        return repRepository.findByName(repName)
                .map(SalesRep::getId)
                .orElse(null);
    }


    /**
     * 单个销售员的销售额（复用已有的 sumAmountByRep）
     */
    public BigDecimal queryTotalAmountByRep(Long repId, LocalDate start, LocalDate end) {
        return orderRepository.sumAmountByRep(repId, start, end);
    }
}
