package com.fms.voucher;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.util.List;
import java.util.Set;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VoucherTypeProvisioner {
    private static final List<Preset> PRESETS = List.of(
        new Preset("GL", "记账凭证", "记", 1),
        new Preset("PAY", "付款凭证", "付", 0),
        new Preset("REC", "收款凭证", "收", 0),
        new Preset("TRF", "转账凭证", "转", 0));

    private final SqlSessionTemplate sessions;

    public VoucherTypeProvisioner(SqlSessionTemplate sessions) {
        this.sessions = sessions;
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public void initialize(ProvisioningContext context) {
        ProvisioningContext.requireForMapper(context);
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new TenantLifecycleFenceException("企业凭证类型初始化需要绑定主事务的Mapper");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        var mapper = sessions.getMapper(VoucherCoreMapper.class);
        if (!mapper.queryProvisioningTypeRows(context).isEmpty()) {
            throw new TenantLifecycleFenceException("企业已有凭证类型，不能重复初始化");
        }
        var rows = PRESETS.stream().map(Preset::toRow).toList();
        if (mapper.insertProvisioningTypeRows(context, rows) != rows.size()) throw invalidCopy();
        var stored = mapper.queryProvisioningTypeRows(context);
        if (stored.size() != PRESETS.size()) throw invalidCopy();
        for (int index = 0; index < PRESETS.size(); index++) {
            if (!PRESETS.get(index).matches(stored.get(index))) throw invalidCopy();
        }
        context.assertBound(sessions.getConnection());
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public boolean ensureForTemplateInitialization(TenantTableRouteService routes, VoucherBusinessScope templates,
        Set<String> requiredTypes) {
        templates.requireInitializationVoucherMapper(sessions);
        var mapper = sessions.getMapper(VoucherCoreMapper.class);
        var stored = mapper.findTypeRows(templates);
        boolean created = false;
        if (stored.isEmpty()) {
            try (var types = routes.currentInitializationVoucherTypes(templates, sessions)) {
                types.requireInitializationVoucherMapper(sessions);
                if (!mapper.findTypeRows(types).isEmpty() || mapper.hasInitializationVoucherTypeHistory(types)) throw missingTypes();
                for (var preset : PRESETS) {
                    if (mapper.insertType(types, preset.toRow()) != 1) throw invalidCopy();
                }
                stored = mapper.findTypeRows(types);
                if (stored.size() != PRESETS.size()) throw invalidCopy();
                for (int index = 0; index < PRESETS.size(); index++) {
                    if (!PRESETS.get(index).matches(stored.get(index))) throw invalidCopy();
                }
                types.checkCurrentAction();
                created = true;
            }
        }
        for (var preset : PRESETS) {
            var rows = stored.stream().filter(row -> preset.code().equals(row.typeCode)).toList();
            if (rows.size() != 1 || !Integer.valueOf(1).equals(rows.getFirst().systemPreset)
                || requiredTypes.contains(preset.code()) && !Integer.valueOf(1).equals(rows.getFirst().enabled)) {
                throw missingTypes();
            }
        }
        if (!PRESETS.stream().map(Preset::code).toList().containsAll(requiredTypes)) throw missingTypes();
        templates.checkCurrentAction();
        return created;
    }

    private static BusinessException missingTypes() {
        return new BusinessException(1092, "本企业的系统预置凭证类型缺失、停用或原始记录待核", HttpStatus.CONFLICT);
    }

    private record Preset(String code, String name, String word, int defaultType) {
        VoucherCoreRow.Type toRow() {
            var row = new VoucherCoreRow.Type();
            row.typeCode = code;
            row.typeName = name;
            row.voucherWord = word;
            row.numberPrefix = word + "-";
            row.numberRule = "MONTHLY";
            row.defaultType = defaultType;
            row.enabled = 1;
            row.systemPreset = 1;
            return row;
        }

        boolean matches(VoucherCoreRow.Type row) {
            return row != null && code.equals(row.typeCode) && name.equals(row.typeName) && word.equals(row.voucherWord)
                && (word + "-").equals(row.numberPrefix) && "MONTHLY".equals(row.numberRule)
                && Integer.valueOf(defaultType).equals(row.defaultType)
                && Integer.valueOf(1).equals(row.enabled) && Integer.valueOf(1).equals(row.systemPreset);
        }
    }

    private static TenantLifecycleFenceException invalidCopy() {
        return new TenantLifecycleFenceException("企业凭证类型的实际结果与系统预置不一致");
    }
}
