package com.fms.asset;

import java.util.Set;

/** 原稳定调度身份；不代表不可变执行快照，也不证明关联记录的企业归属。 */
public record AssetDepreciationTaskRow(Long taskId, Integer accountingYear, Integer accountingMonth,
    String idempotencyKey, String triggerSource, String operatorName, String statusCode,
    String blockersJson, Long batchId, Long voucherId, String voucherInternalNo,
    String startedAtIso, String finishedAtIso) {

    private static final Set<String> STATUS_CODES = Set.of("待执行", "计算中", "校验失败", "草稿已生成",
        "已复核", "已记账", "已撤销", "已冲销");

    public AssetDepreciationTaskRow {
        AssetStateRowValues.positiveId(taskId, "任务ID", false);
        if (accountingYear == null || accountingYear < 1 || accountingYear > 9999
            || accountingMonth == null || accountingMonth < 1 || accountingMonth > 12) {
            throw new IllegalArgumentException("任务期间非法");
        }
        AssetStateRowValues.nonBlank(idempotencyKey, "原幂等键");
        AssetStateRowValues.text(triggerSource, "原触发来源", true);
        AssetStateRowValues.text(operatorName, "原操作者", true);
        AssetStateRowValues.nonBlank(statusCode, "任务状态");
        if (!STATUS_CODES.contains(statusCode)) { throw new IllegalArgumentException("任务状态未知"); }
        AssetStateRowValues.strings(blockersJson);
        AssetStateRowValues.positiveId(batchId, "批次ID", true);
        AssetStateRowValues.positiveId(voucherId, "凭证ID", true);
        AssetStateRowValues.text(voucherInternalNo, "原凭证编号", true);
        AssetStateRowValues.time(startedAtIso);
        AssetStateRowValues.time(finishedAtIso);
    }

    static AssetDepreciationTaskRow fromTask(AssetDepreciationTask task) {
        if (task == null) throw new IllegalArgumentException("折旧任务不能为空");
        return new AssetDepreciationTaskRow(task.taskId(), task.year(), task.month(), task.idempotencyKey(),
            task.triggerSource(), task.operator(), task.status(), AssetStateRowValues.encodeStrings(task.blockers()),
            task.batchId(), task.voucherId(), task.voucherInternalNo(), AssetStateRowValues.encodeTime(task.startedAt()),
            AssetStateRowValues.encodeTime(task.finishedAt()));
    }

    AssetDepreciationTask toTask(String trustedTenantCode) {
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        return new AssetDepreciationTask(taskId, trustedTenantCode, accountingYear, accountingMonth,
            idempotencyKey, triggerSource, operatorName, statusCode, AssetStateRowValues.strings(blockersJson),
            batchId, voucherId, voucherInternalNo, AssetStateRowValues.time(startedAtIso),
            AssetStateRowValues.time(finishedAtIso));
    }
}
