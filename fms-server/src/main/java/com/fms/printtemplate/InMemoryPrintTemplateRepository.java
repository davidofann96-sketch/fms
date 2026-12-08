package com.fms.printtemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class InMemoryPrintTemplateRepository implements PrintTemplateRepository {
    private final Map<String, PrintTemplateRecord> templates = new LinkedHashMap<>();

    @Override
    public synchronized PrintTemplateRecord save(PrintTemplateRecord record) {
        templates.put(key(record.tenantCode(), record.templateCode()), record);
        return record;
    }

    @Override
    public synchronized Optional<PrintTemplateRecord> find(String tenantCode, String templateCode) {
        return Optional.ofNullable(templates.get(key(tenantCode, templateCode)));
    }

    @Override
    public synchronized Optional<PrintTemplateRecord> findAny(String templateCode) {
        return templates.values().stream()
            .filter(record -> record.templateCode().equals(templateCode))
            .findFirst();
    }

    @Override
    public synchronized List<PrintTemplateRecord> findByTenant(String tenantCode) {
        List<PrintTemplateRecord> result = new ArrayList<>();
        for (PrintTemplateRecord template : templates.values()) {
            if ("SYSTEM".equals(template.tenantCode()) || tenantCode.equals(template.tenantCode())) {
                result.add(template);
            }
        }
        result.sort(Comparator
            .comparing((PrintTemplateRecord item) -> PrintTemplateRecord.SYSTEM_SOURCE.equals(item.source()) ? 0 : 1)
            .thenComparingInt(item -> voucherTypeOrder(item.voucherType()))
            .thenComparing(PrintTemplateRecord::templateCode));
        return result;
    }

    @Override
    public synchronized void delete(String tenantCode, String templateCode) {
        templates.remove(key(tenantCode, templateCode));
    }

    @Override
    public synchronized void clear() {
        templates.clear();
    }

    synchronized void initializeSystemPresets() {
        if (templates.containsKey(key("SYSTEM", "SYS-JZ-STD"))) {
            return;
        }
        List<String> components = List.of("公司名称", "凭证编号", "凭证日期", "凭证字", "分录表", "合计金额", "制单人", "复核人", "记账人", "打印日期");
        save(new PrintTemplateRecord("SYSTEM", "SYS-JZ-STD", "记账凭证（标准）", "记账凭证", PrintTemplateRecord.SYSTEM_SOURCE, false, true, "", components));
        save(new PrintTemplateRecord("SYSTEM", "SYS-SK-STD", "收款凭证（标准）", "收款凭证", PrintTemplateRecord.SYSTEM_SOURCE, false, true, "", components));
        save(new PrintTemplateRecord("SYSTEM", "SYS-FK-STD", "付款凭证（标准）", "付款凭证", PrintTemplateRecord.SYSTEM_SOURCE, false, true, "", components));
        save(new PrintTemplateRecord("SYSTEM", "SYS-ZZ-STD", "转账凭证（标准）", "转账凭证", PrintTemplateRecord.SYSTEM_SOURCE, false, true, "", components));
    }

    private String key(String tenantCode, String templateCode) {
        return tenantCode + "::" + templateCode;
    }

    private int voucherTypeOrder(String voucherType) {
        return switch (voucherType) {
            case "记账凭证" -> 1;
            case "收款凭证" -> 2;
            case "付款凭证" -> 3;
            case "转账凭证" -> 4;
            default -> 99;
        };
    }
}
