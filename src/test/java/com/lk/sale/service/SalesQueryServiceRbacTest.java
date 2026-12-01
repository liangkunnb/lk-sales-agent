package com.lk.sale.service;

import com.lk.sale.repository.ProductRepository;
import com.lk.sale.repository.SalesOrderRepository;
import com.lk.sale.repository.SalesRegionRepository;
import com.lk.sale.repository.SalesRepRepository;
import com.lk.sale.security.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RBAC 行级收敛的纯单元测试（Mockito，无 Spring 上下文 / 无 DB / 无 LLM）。
 *
 * 验证「鉴权下沉数据层」：SALES_REP 只能看自己、SALES_MANAGER 只能看本区、
 * SALES_DIRECTOR 全量，且收敛发生在 Service 层传给仓储的参数上。
 */
class SalesQueryServiceRbacTest {

    private SalesOrderRepository orderRepo;
    private SalesRepRepository repRepo;
    private ProductRepository productRepo;
    private SalesRegionRepository regionRepo;
    private SalesQueryService service;

    private final LocalDate start = LocalDate.of(2025, 1, 1);
    private final LocalDate end = LocalDate.of(2025, 12, 31);

    @BeforeEach
    void setUp() {
        orderRepo = mock(SalesOrderRepository.class);
        repRepo = mock(SalesRepRepository.class);
        productRepo = mock(ProductRepository.class);
        regionRepo = mock(SalesRegionRepository.class);
        service = new SalesQueryService(orderRepo, repRepo, productRepo, regionRepo);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private void loginAsRep() {
        UserContext.set(new UserContext.UserInfo(3L, "张磊", "SALES_REP", 1L, 3L));
    }

    private void loginAsManager() {
        UserContext.set(new UserContext.UserInfo(2L, "李主管", "SALES_MANAGER", 2L, null));
    }

    private void loginAsDirector() {
        UserContext.set(new UserContext.UserInfo(1L, "王总", "SALES_DIRECTOR", null, null));
    }

    @Test
    void repRanking_repForcedToOwnRepAndRegion() {
        loginAsRep();
        service.queryRepRanking(start, end, 5, null);
        verify(orderRepo).findRepRanking(eq(start), eq(end), eq(1L), eq(3L));
    }

    @Test
    void repRanking_managerForcedToOwnRegion() {
        loginAsManager();
        service.queryRepRanking(start, end, 5, null);
        verify(orderRepo).findRepRanking(eq(start), eq(end), eq(2L), isNull());
    }

    @Test
    void repRanking_directorSeesAll() {
        loginAsDirector();
        service.queryRepRanking(start, end, 5, null);
        verify(orderRepo).findRepRanking(eq(start), eq(end), isNull(), isNull());
    }

    @Test
    void repRanking_directorCanFilterByRegion() {
        loginAsDirector();
        service.queryRepRanking(start, end, 5, 3L);
        verify(orderRepo).findRepRanking(eq(start), eq(end), eq(3L), isNull());
    }

    @Test
    void regionRanking_managerScopedToOwnRegion() {
        loginAsManager();
        service.queryRegionRanking(start, end);
        verify(orderRepo).findRegionRanking(eq(start), eq(end), eq(2L));
    }

    @Test
    void productRanking_repForcedToOwnRep() {
        loginAsRep();
        service.queryProductRanking(start, end, 10);
        verify(orderRepo).findProductRanking(eq(start), eq(end), eq(1L), eq(3L));
    }

    @Test
    void totalAmount_repUsesSumByRepNotByRegion() {
        loginAsRep();
        when(orderRepo.sumAmountByRep(3L, start, end)).thenReturn(BigDecimal.TEN);
        service.queryTotalAmount(null, start, end);
        verify(orderRepo).sumAmountByRep(eq(3L), eq(start), eq(end));
        verify(orderRepo, never()).sumAmountByRegion(any(), any(), any());
    }

    @Test
    void totalAmount_managerUsesSumByRegion() {
        loginAsManager();
        when(orderRepo.sumAmountByRegion(2L, start, end)).thenReturn(BigDecimal.TEN);
        service.queryTotalAmount(null, start, end);
        verify(orderRepo).sumAmountByRegion(eq(2L), eq(start), eq(end));
    }

    @Test
    void refundRates_repScopedToOwnRep() {
        loginAsRep();
        service.queryRefundRates(start, end);
        verify(orderRepo).findRefundRateByRep(eq(start), eq(end), eq(1L), eq(3L));
    }

    @Test
    void monthlyTrend_managerScopedToOwnRegion() {
        loginAsManager();
        service.queryMonthlyTrend(null, 6);
        verify(orderRepo).findMonthlyTrend(eq(2L), isNull(), any(LocalDate.class), any(LocalDate.class));
    }

    @Test
    void scopeKey_reflectsIdentity() {
        UserContext.clear();
        assertEquals("anon", UserContext.scopeKey());

        loginAsDirector();
        assertEquals("1:SALES_DIRECTOR", UserContext.scopeKey());
    }
}
