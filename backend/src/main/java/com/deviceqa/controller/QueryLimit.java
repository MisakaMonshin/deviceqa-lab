package com.deviceqa.controller;

import com.deviceqa.exception.BusinessValidationException;

final class QueryLimit {
    private QueryLimit() {}

    static int parse(String value) {
        if (value == null) return 100;
        if (value.isBlank()) throw new BusinessValidationException("INVALID_LIMIT", "limit 不能为空");
        return Integer.parseInt(value);
    }
}
