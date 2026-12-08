package com.fms.initialbalance;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** 一份期初组合金额及该金额对应的稳定辅助值。 */
public record InitialBalanceCombination(String key,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal amount, String amountText, List<Item> items) {

    public InitialBalanceCombination { items = List.copyOf(items); }

    public record Item(String dimTypeId, String valueId, String dimName, String valueCode, String valueName) {}

    public record Input(String amount, List<Selection> items) {}

    public record Selection(String dimTypeId, String valueId) {}

    @Getter
    @Setter
    public static final class Row {
        private String subjectCode;
        private String combinationKey;
        private Integer combinationOrdinal;
        private BigDecimal amount;
        private String amountText;
        private Integer dimensionOrdinal;
        private String dimTypeId;
        private Long valueId;
        private String dimName;
        private String valueCode;
        private String valueName;
    }
}
