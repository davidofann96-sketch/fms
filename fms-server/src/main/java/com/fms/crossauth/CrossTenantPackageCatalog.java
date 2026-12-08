package com.fms.crossauth;

import com.fms.auth.CrossTenantActionCode;
import com.fms.common.exception.BusinessException;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 13唯一维护的不可变业务包语义；动作集合不是当前开放、分配或业务访问证明。 */
public final class CrossTenantPackageCatalog {
    /** 本次正式1.1合同的首个技术版本标识；不得作为已有关系或请求的缺省值。 */
    public static final String INITIAL_SEMANTICS_VERSION = "V11-1";
    public enum PermissionPackage { QUERY, VOUCHER_REVIEW, AUDIT }
    private static final Map<PermissionPackage, List<CrossTenantActionCode>> INITIAL;
    static {
        var packages = new EnumMap<PermissionPackage, List<CrossTenantActionCode>>(PermissionPackage.class);
        packages.put(PermissionPackage.QUERY, List.of(CrossTenantActionCode.LEDGER_BALANCE_VIEW,
            CrossTenantActionCode.LEDGER_GENERAL_VIEW, CrossTenantActionCode.LEDGER_DETAIL_VIEW,
            CrossTenantActionCode.REPORT_FORMAL_VIEW, CrossTenantActionCode.REPORT_TRIAL_VIEW,
            CrossTenantActionCode.VOUCHER_VIEW));
        packages.put(PermissionPackage.VOUCHER_REVIEW, List.of(CrossTenantActionCode.VOUCHER_REVIEW));
        packages.put(PermissionPackage.AUDIT, List.of(CrossTenantActionCode.AUDIT_VIEW));
        INITIAL = Collections.unmodifiableMap(packages);
    }
    private CrossTenantPackageCatalog() {}

    public static Map<PermissionPackage, List<CrossTenantActionCode>> packageActions(String semanticsVersion) {
        requireVersion(semanticsVersion);
        return INITIAL;
    }
    public static List<CrossTenantActionCode> packageActions(String semanticsVersion, PermissionPackage permission) {
        requireVersion(semanticsVersion);
        if (permission == null) throw invalidInput();
        return INITIAL.get(permission);
    }
    /** 分别按关系与成员固定版本解释后求动作交集，不代替当前授权、模块或入口核验。 */
    public static Set<CrossTenantActionCode> intersectPackageActions(String authorizationVersion, Set<PermissionPackage> authorized,
            String assignmentVersion, Set<PermissionPackage> assigned) {
        var relationship = expand(authorizationVersion, authorized);
        var member = expand(assignmentVersion, assigned);
        relationship.retainAll(member);
        return Collections.unmodifiableSet(relationship);
    }
    private static LinkedHashSet<CrossTenantActionCode> expand(String version, Set<PermissionPackage> permissions) {
        requireVersion(version);
        if (permissions == null || permissions.stream().anyMatch(java.util.Objects::isNull)) throw invalidInput();
        var result = new LinkedHashSet<CrossTenantActionCode>();
        for (var permission : PermissionPackage.values()) if (permissions.contains(permission)) result.addAll(INITIAL.get(permission));
        return result;
    }
    private static void requireVersion(String version) {
        if (version == null || !version.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,15}")) throw invalidInput();
        if (!INITIAL_SEMANTICS_VERSION.equals(version)) {
            throw new BusinessException(90130004, "权限包语义版本不可用，请重新读取", HttpStatus.CONFLICT);
        }
    }
    private static BusinessException invalidInput() {
        return new BusinessException(90130001, "权限包或语义版本参数无效", HttpStatus.BAD_REQUEST);
    }
}
