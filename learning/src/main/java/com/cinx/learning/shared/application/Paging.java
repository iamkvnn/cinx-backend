package com.cinx.learning.shared.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;

/** The page and size rule every paged list endpoint applies before it queries. */
public final class Paging {

    private Paging() {
    }

    /** Pages and sizes count from 1. */
    public static void validate(int page, int size) {
        if (page < 1) {
            throw new BadRequestException(ErrorCode.INVALID_PAGINATION, "page must be greater than or equal to 1");
        }
        if (size < 1) {
            throw new BadRequestException(ErrorCode.INVALID_PAGINATION, "size must be greater than or equal to 1");
        }
    }
}
