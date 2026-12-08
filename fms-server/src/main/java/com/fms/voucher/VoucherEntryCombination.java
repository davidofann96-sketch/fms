package com.fms.voucher;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fms.auxiliary.AuxiliaryService;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;

/** 已核分录分配及保存时的显示快照，历史读取无须按当前名称重新解析。 */
public record VoucherEntryCombination(
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal debit,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal credit,
    List<Item> items
) {
    public VoucherEntryCombination {
        items = List.copyOf(items);
    }

    public record Item(String dimTypeId, String valueId, String dimCode, String dimName, String valueCode, String valueName) { }

    String key() {
        var identities = new LinkedHashMap<String, String>();
        for (var item : items) {
            if (identities.putIfAbsent(item.dimTypeId(), item.valueId()) != null) {
                throw new IllegalStateException("凭证组合重复维度");
            }
        }
        return AuxiliaryService.voucherCombinationKey(identities);
    }
}
