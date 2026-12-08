package com.fms.printtemplate;

import java.util.List;
import java.util.Optional;

public interface PrintTemplateRepository {
    PrintTemplateRecord save(PrintTemplateRecord record);

    Optional<PrintTemplateRecord> find(String tenantCode, String templateCode);

    Optional<PrintTemplateRecord> findAny(String templateCode);

    List<PrintTemplateRecord> findByTenant(String tenantCode);

    void delete(String tenantCode, String templateCode);

    void clear();
}
