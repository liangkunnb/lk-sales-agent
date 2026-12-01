package com.lk.sale.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

public record OrderLineDTO(
        String orderNo,
        LocalDate orderDate,
        String repName,
        String customerName,
        BigDecimal amount,
        String status
) {}
