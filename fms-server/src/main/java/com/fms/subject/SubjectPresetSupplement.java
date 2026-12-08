package com.fms.subject;

import com.fms.common.exception.BusinessException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/** 平台科目补齐既有企业版本的逐行决定。 */
public final class SubjectPresetSupplement {
    private SubjectPresetSupplement() {}

    public enum Outcome { ADD, SKIP, DISABLED_CHOICE, CONFLICT }
    public enum Action { KEEP_DISABLED, ENABLE }
    public record Item(String subjectCode, Outcome outcome, String reason) {}
    public record Choice(String subjectCode, Action action) {}
    public record Preview(int year, String versionCode, String lifecycleStatus, String presetVersionCode,
        String sourceRevision, String targetRevision, List<Item> items, List<String> blockers) {}
    public record Result(int year, String versionCode, String presetVersionCode, String sourceRevision,
        String targetRevision, List<String> addedCodes, List<String> skippedCodes,
        List<String> keptDisabledCodes, List<String> enabledCodes) {}
    public record Command(String presetVersionCode, String expectedSourceRevision, String expectedTargetRevision,
        String changeReason, List<Choice> disabledChoices) {
        void validate() {
            if (presetVersionCode == null || presetVersionCode.isBlank() || expectedSourceRevision == null
                || !expectedSourceRevision.matches("[0-9a-f]{64}") || expectedTargetRevision == null
                || !expectedTargetRevision.matches("[0-9a-f]{64}") || changeReason == null || changeReason.isBlank()
                || disabledChoices == null) throw invalid("请提供来源版本、预检修订、变更原因和停用科目选择");
        }

        Map<String, Action> choicesFor(List<Item> items) {
            var choices = new HashMap<String, Action>();
            for (var choice : disabledChoices) {
                if (choice == null || choice.subjectCode() == null || choice.action() == null
                    || choices.putIfAbsent(choice.subjectCode(), choice.action()) != null) {
                    throw invalid("停用科目选择缺少编码、处理方式或存在重复");
                }
            }
            var required = items.stream().filter(item -> item.outcome() == Outcome.DISABLED_CHOICE)
                .map(Item::subjectCode).toList();
            if (required.size() != choices.size() || !choices.keySet().containsAll(required)) {
                throw invalid("请逐项选择所有同义停用科目，且只提交这些科目");
            }
            return choices;
        }
    }

    static Item compare(AccountingSubjectRecord source, AccountingSubjectRecord target) {
        String code = source.subjectCode();
        if (target == null) return new Item(code, Outcome.ADD, "企业版本缺少此科目，可按预置编码新增");
        if (!source.subjectName().equals(target.subjectName()) || !source.category().equals(target.category())
                || !Objects.toString(source.parentCode(), "").equals(Objects.toString(target.parentCode(), ""))
                || source.level() != target.level() || !source.direction().equals(target.direction())
                || source.leaf() != target.leaf()) {
            return new Item(code, Outcome.CONFLICT, "同码科目的名称、类别、父级、级次、方向或末级资格不同");
        }
        return target.enabled() ? new Item(code, Outcome.SKIP, "已存在同义启用科目")
            : new Item(code, Outcome.DISABLED_CHOICE, "同义科目已停用，请选择保留停用或重新启用");
    }

    static BusinessException conflict(String reason) {
        return new BusinessException(409104, reason, HttpStatus.CONFLICT);
    }
    static BusinessException invalid(String reason) {
        return new BusinessException(4002, reason, HttpStatus.BAD_REQUEST);
    }
}
