package com.fms.auxiliary;

import java.util.List;

/** 所属模块在原事务下读出的前序、金额、现有分配和本次补录可选维度。 */
public record AuxiliarySupplementEditorState(String expectedState, String debit, String credit, String balanceDirection,
    List<Group> groups, List<Dimension> dimensions) {

    public record Group(String debit, String credit, List<Item> items) { }

    public record Item(String dimTypeId, String valueId, String valueName) { }

    public record Dimension(String dimTypeId, String name, boolean required, List<AuxiliaryService.BusinessValue> values) { }
}
