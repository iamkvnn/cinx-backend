package com.cinx.commerce.voucher.infrastructure.persistence;

import com.cinx.commerce.voucher.domain.Voucher;
import org.springframework.stereotype.Component;


@Component
class VoucherPersistenceMapper {

    Voucher toDomain(VoucherJpaEntity entity) {
        return Voucher.builder().id(entity.getId()).code(entity.getCode()).discountType(entity.getDiscountType())
                .discountValue(entity.getDiscountValue()).maxDiscountAmount(entity.getMaxDiscountAmount())
                .minimumEligibleAmount(entity.getMinimumEligibleAmount()).minimumEligibleItems(entity.getMinimumEligibleItems())
                .totalUsageLimit(entity.getTotalUsageLimit()).usedCount(entity.getUsedCount()).perUserLimit(entity.getPerUserLimit())
                .firstPurchaseOnly(entity.isFirstPurchaseOnly()).validFrom(entity.getValidFrom()).validTo(entity.getValidTo())
                .active(entity.isActive()).build();
    }

    VoucherJpaEntity toEntity(Voucher voucher) {
        VoucherJpaEntity entity = new VoucherJpaEntity();
        entity.setId(voucher.getId());
        update(entity, voucher);
        return entity;
    }

    void update(VoucherJpaEntity entity, Voucher voucher) {
        entity.setCode(voucher.getCode());
        entity.setDiscountType(voucher.getDiscountType());
        entity.setDiscountValue(voucher.getDiscountValue());
        entity.setMaxDiscountAmount(voucher.getMaxDiscountAmount());
        entity.setMinimumEligibleAmount(voucher.getMinimumEligibleAmount());
        entity.setMinimumEligibleItems(voucher.getMinimumEligibleItems());
        entity.setTotalUsageLimit(voucher.getTotalUsageLimit());
        entity.setUsedCount(voucher.getUsedCount());
        entity.setPerUserLimit(voucher.getPerUserLimit());
        entity.setFirstPurchaseOnly(voucher.isFirstPurchaseOnly());
        entity.setValidFrom(voucher.getValidFrom());
        entity.setValidTo(voucher.getValidTo());
        entity.setActive(voucher.isActive());
    }
}
