package com.lk.sale.repository;

import com.lk.sale.entity.SalesOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Repository
public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    // 按销售员查
    List<SalesOrder> findByRepIdAndOrderDateBetween(Long repId, LocalDate start, LocalDate end);

    // 按大区查
    List<SalesOrder> findByRegionIdAndOrderDateBetween(Long regionId, LocalDate start, LocalDate end);

    // 按产品查
    List<SalesOrder> findByProductIdAndOrderDateBetween(Long productId, LocalDate start, LocalDate end);

    /**
     * 订单列表：JOIN 销售员、大区，按名称过滤。
     * COUNT(*) OVER() 在 LIMIT 之前计算，每一行都带过滤后的总条数。
     * regionName / repName 传 null 表示不按该项过滤。
     */
    @Query(value = """
            SELECT o.order_no, o.order_date, r.name, o.customer_name, o.amount, o.status,
                   COUNT(*) OVER() AS total
            FROM sa_sales_order o
            JOIN sa_sales_rep r ON r.id = o.rep_id
            JOIN sa_sales_region g ON g.id = o.region_id
            WHERE o.order_date BETWEEN :start AND :end
              AND (:regionName IS NULL OR g.name = :regionName)
              AND (:repName IS NULL OR r.name = :repName)
            ORDER BY o.order_date DESC, o.id DESC
            """, nativeQuery = true)
    List<Object[]> findOrdersJoined(@Param("regionName") String regionName,
                                    @Param("repName") String repName,
                                    @Param("start") LocalDate start,
                                    @Param("end") LocalDate end,
                                    Pageable pageable);

    // 某大区某时段的完成订单总金额
    @Query("SELECT COALESCE(SUM(o.amount), 0) FROM SalesOrder o " +
           "WHERE o.regionId = :regionId AND o.status = 'COMPLETED' " +
           "AND o.orderDate BETWEEN :start AND :end")
    BigDecimal sumAmountByRegion(@Param("regionId") Long regionId,
                                  @Param("start") LocalDate start,
                                  @Param("end") LocalDate end);

    // 某销售员某时段的完成订单总金额
    @Query("SELECT COALESCE(SUM(o.amount), 0) FROM SalesOrder o " +
           "WHERE o.repId = :repId AND o.status = 'COMPLETED' " +
           "AND o.orderDate BETWEEN :start AND :end")
    BigDecimal sumAmountByRep(@Param("repId") Long repId,
                               @Param("start") LocalDate start,
                               @Param("end") LocalDate end);

    // 各销售员业绩排名（regionId/repId 用于行级权限收敛，null 表示不限）
    @Query("SELECT o.repId, SUM(o.amount) AS total FROM SalesOrder o " +
           "WHERE o.status = 'COMPLETED' AND o.orderDate BETWEEN :start AND :end " +
           "AND (:regionId IS NULL OR o.regionId = :regionId) " +
           "AND (:repId IS NULL OR o.repId = :repId) " +
           "GROUP BY o.repId ORDER BY total DESC")
    List<Object[]> findRepRanking(@Param("start") LocalDate start,
                                   @Param("end") LocalDate end,
                                   @Param("regionId") Long regionId,
                                   @Param("repId") Long repId);

    // 各大区业绩排名（regionId 用于行级权限收敛，null 表示不限）
    @Query("SELECT o.regionId, SUM(o.amount) AS total FROM SalesOrder o " +
           "WHERE o.status = 'COMPLETED' AND o.orderDate BETWEEN :start AND :end " +
           "AND (:regionId IS NULL OR o.regionId = :regionId) " +
           "GROUP BY o.regionId ORDER BY total DESC")
    List<Object[]> findRegionRanking(@Param("start") LocalDate start,
                                      @Param("end") LocalDate end,
                                      @Param("regionId") Long regionId);

    // 各销售员业绩排名（JOIN 姓名、大区；Pageable 控制 TopN）
    @Query("""
            SELECT o.repId, r.name, r.regionId, g.name, SUM(o.amount), COUNT(o)
            FROM SalesOrder o
            JOIN SalesRep r ON r.id = o.repId
            JOIN SalesRegion g ON g.id = r.regionId
            WHERE o.status = 'COMPLETED' AND o.orderDate BETWEEN :start AND :end
            GROUP BY o.repId, r.name, r.regionId, g.name
            ORDER BY SUM(o.amount) DESC
            """)
    List<Object[]> findRegionRankingNew(@Param("start") LocalDate start,
                                  @Param("end") LocalDate end,
                                  Pageable pageable);

    // 各大区业绩排名（JOIN 大区名；含订单数、利润）
    @Query("""
            SELECT o.regionId, g.name, SUM(o.amount), COUNT(o), COALESCE(SUM(o.profit), 0)
            FROM SalesOrder o
            JOIN SalesRegion g ON g.id = o.regionId
            WHERE o.status = 'COMPLETED' AND o.orderDate BETWEEN :start AND :end
            GROUP BY o.regionId, g.name
            ORDER BY SUM(o.amount) DESC
            """)
    List<Object[]> findRegionRankingJoined(@Param("start") LocalDate start,
                                           @Param("end") LocalDate end);

    // 各产品销售排名（regionId/repId 用于行级权限收敛，null 表示不限）
    @Query("SELECT o.productId, SUM(o.amount) AS total, SUM(o.quantity) AS qty " +
           "FROM SalesOrder o WHERE o.status = 'COMPLETED' " +
           "AND o.orderDate BETWEEN :start AND :end " +
           "AND (:regionId IS NULL OR o.regionId = :regionId) " +
           "AND (:repId IS NULL OR o.repId = :repId) " +
           "GROUP BY o.productId ORDER BY total DESC")
    List<Object[]> findProductRanking(@Param("start") LocalDate start,
                                       @Param("end") LocalDate end,
                                       @Param("regionId") Long regionId,
                                       @Param("repId") Long repId);

    // 各产品销售排名（JOIN 产品信息；Pageable 控制 TopN）
    @Query("""
            SELECT o.productId, p.skuCode, p.name, p.category, SUM(o.amount), SUM(o.quantity)
            FROM SalesOrder o
            JOIN Product p ON p.id = o.productId
            WHERE o.status = 'COMPLETED' AND o.orderDate BETWEEN :start AND :end
            GROUP BY o.productId, p.skuCode, p.name, p.category
            ORDER BY SUM(o.amount) DESC
            """)
    List<Object[]> findProductRankingJoined(@Param("start") LocalDate start,
                                            @Param("end") LocalDate end,
                                            Pageable pageable);

    // 月度汇总（用于趋势分析）
    @Query(value = "SELECT DATE_FORMAT(order_date, '%Y-%m') AS month, " +
                   "SUM(amount) AS total, COUNT(*) AS order_count " +
                   "FROM sa_sales_order WHERE status = 'COMPLETED' " +
                   "AND (:regionId IS NULL OR region_id = :regionId) " +
                   "AND (:repId IS NULL OR rep_id = :repId) " +
                   "AND order_date BETWEEN :start AND :end " +
                   "GROUP BY month ORDER BY month",
           nativeQuery = true)
    List<Object[]> findMonthlyTrend(@Param("regionId") Long regionId,
                                     @Param("repId") Long repId,
                                     @Param("start") LocalDate start,
                                     @Param("end") LocalDate end);

    // 产品最近一次出单日期（用于预警）
    @Query("SELECT MAX(o.orderDate) FROM SalesOrder o " +
           "WHERE o.productId = :productId AND o.status = 'COMPLETED'")
    LocalDate findLastOrderDateByProduct(@Param("productId") Long productId);

    // 某销售员的退单率统计
    @Query("SELECT o.repId, " +
           "SUM(CASE WHEN o.status = 'REFUNDED' THEN 1 ELSE 0 END) AS refunded, " +
           "COUNT(*) AS total " +
           "FROM SalesOrder o WHERE o.orderDate BETWEEN :start AND :end " +
           "AND (:regionId IS NULL OR o.regionId = :regionId) " +
           "AND (:repId IS NULL OR o.repId = :repId) " +
           "GROUP BY o.repId")
    List<Object[]> findRefundRateByRep(@Param("start") LocalDate start,
                                        @Param("end") LocalDate end,
                                        @Param("regionId") Long regionId,
                                        @Param("repId") Long repId);

    // 某大区某时段的订单数（用于异常检测）
    @Query("SELECT COUNT(o) FROM SalesOrder o " +
           "WHERE o.regionId = :regionId AND o.status = 'COMPLETED' " +
           "AND o.orderDate BETWEEN :start AND :end")
    Long countCompletedByRegion(@Param("regionId") Long regionId,
                                 @Param("start") LocalDate start,
                                 @Param("end") LocalDate end);
}