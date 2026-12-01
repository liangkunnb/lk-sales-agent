package com.lk.sale.controller;

public record ChatResponse(
        String sessionId,
        String reply,
        long durationMs
) {}
