package com.cinx.commerce.voucher.application;

import com.cinx.commerce.voucher.application.command.CreateVoucherCommand;
import com.cinx.commerce.voucher.application.command.UpdateVoucherCommand;
import com.cinx.commerce.voucher.application.query.VoucherPreview;
import com.cinx.commerce.voucher.application.query.VoucherView;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;

public interface IVoucherService {
    VoucherView create(CreateVoucherCommand command);

    PageResult<VoucherView> findAll(PageQuery page);

    VoucherView findByCode(String code);

    /** The voucher's effect on the whole cart, or on `courseIds` only when some are named. */
    VoucherPreview preview(String userId, String code, java.util.List<String> courseIds);

    default VoucherPreview preview(String userId, String code) {
        return preview(userId, code, null);
    }

    VoucherView update(String code, UpdateVoucherCommand command);

    VoucherView setActive(String code, boolean active);
}
