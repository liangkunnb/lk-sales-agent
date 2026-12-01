package com.lk.sale.dto;

import java.util.List;

public record OrderQueryResult(long total, List<OrderLineDTO> lines) {}
