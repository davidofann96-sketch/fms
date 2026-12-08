package com.fms.auth;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fms.role.DataScope;
import com.fms.tenant.TenantLifecycleFenceException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 同一原范围内读取并校验本人角色，生成不可变的逐动作授权事实。 */
@Service
public final class CurrentTenantEffectivePermissionsReader {
    private static final JsonFactory JSON = new JsonFactory();
    private final CurrentTenantMemberReader members;
    private final TenantRolePermissionFactsMapper roles;

    public CurrentTenantEffectivePermissionsReader(CurrentTenantMemberReader members, TenantRolePermissionFactsMapper roles) {
        this.members = members;
        this.roles = roles;
    }

    public CurrentHomePermissions readCurrentHomePermissions() {
        var scope = members.openHomeUserReadScope();
        try {
            return readCurrentHomePermissions(scope);
        } finally {
            scope.close();
        }
    }

    public CurrentHomePermissions readCurrentPrintHomePermissions(org.mybatis.spring.SqlSessionTemplate sessions) {
        try (var scope = members.openPrintHomeUserReadScope(sessions)) {
            return readCurrentHomePermissions(scope, sessions.getMapper(TenantRolePermissionFactsMapper.class));
        }
    }

    CurrentHomePermissions readCurrentHomePermissions(CurrentTenantMemberReader.HomeUserReadScope scope) {
        return readCurrentHomePermissions(scope, roles);
    }

    CurrentHomePermissions readCurrentHomePermissions(CurrentTenantMemberReader.HomeUserReadScope scope,
        TenantRolePermissionFactsMapper fixedRoles) {
        return readCurrentHomePermissions(scope, fixedRoles, false);
    }

    CurrentHomePermissions readCurrentHomePermissionsForFieldRules(CurrentTenantMemberReader.HomeUserReadScope scope,
        TenantRolePermissionFactsMapper fixedRoles) {
        return readCurrentHomePermissions(scope, fixedRoles, true);
    }

    private CurrentHomePermissions readCurrentHomePermissions(CurrentTenantMemberReader.HomeUserReadScope scope,
        TenantRolePermissionFactsMapper fixedRoles, boolean lockForFieldRules) {
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
        String homeTenantCode = scope.getHomeTenantCode();
        Long userId = scope.getUserId();
        var rows = lockForFieldRules
            ? fixedRoles.selectCurrentHomeRolesForFieldRules(CurrentTenantMemberReader.HomeUserReadScope.require(scope))
            : fixedRoles.selectCurrentHomeRoles(CurrentTenantMemberReader.HomeUserReadScope.require(scope));
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
        if (rows == null || rows.isEmpty()) {
            throw new TenantLifecycleFenceException("本人企业用户资料缺失");
        }
        var first = rows.getFirst();
        if (first == null) throw new TenantLifecycleFenceException("本人企业用户资料缺失");
        for (var row : rows) {
            if (row == null) {
                throw new TenantLifecycleFenceException("本人企业用户资料缺失");
            }
            if (!Objects.equals(first.roleCodesJson(), row.roleCodesJson())) {
                throw new TenantLifecycleFenceException("本人企业用户的当前角色引用不一致");
            }
            TenantUserFactsRow user;
            try {
                user = new TenantUserFactsRow(row.userId(), row.username(), row.realName(), row.phone(), row.email(),
                    row.roleCodesJson(), row.permissionsSnapshotJson(), row.dataScopeSnapshot(),
                    row.userEnabled(), row.userDeleted(), row.createdBy());
            } catch (TenantUserFactsRow.InvalidFactsException safeInner) {
                throw new TenantLifecycleFenceException("企业用户原事实校验失败", safeInner);
            }
            CurrentTenantUserFactsReader.requireMatchingFacts(scope, user);
        }
        var references = requireReferencedRoles(rows);
        var roleGrants = requireCompleteRoleFacts(rows, references);
        var result = new CurrentHomePermissions(homeTenantCode, userId, roleGrants);
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
        return result;
    }

    private static Set<ByteBuffer> requireReferencedRoles(List<TenantRolePermissionFactsRow> rows) {
        String original = rows.get(0).roleCodesJson();
        if (original == null) {
            throw new TenantLifecycleFenceException("企业角色引用与当前角色事实不一致");
        }
        var references = new HashSet<ByteBuffer>();
        try {
            for (String roleCode : TenantUserFactsRow.parseStringArrayStrict(original)) {
                var encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(roleCode));
                if (encoded.remaining() == 0 || encoded.remaining() > 256 || !references.add(encoded)) {
                    throw new TenantLifecycleFenceException("企业角色引用与当前角色事实不一致");
                }
            }
        } catch (IOException | TenantUserFactsRow.InvalidFactsException invalid) {
            throw new TenantLifecycleFenceException("企业角色引用与当前角色事实不一致");
        }
        return references;
    }

    private static List<RoleGrant> requireCompleteRoleFacts(List<TenantRolePermissionFactsRow> rows,
        Set<ByteBuffer> references) {
        if (references.isEmpty() && rows.size() == 1) {
            var row = rows.get(0);
            if (row.roleId() == null && row.roleCode() == null && row.roleDataScope() == null
                && row.rolePermissionsJson() == null && row.roleEnabled() == null && row.roleRevision() == null) {
                return List.of();
            }
        }
        var roleIds = new HashSet<Long>();
        var roleCodes = new HashSet<ByteBuffer>();
        var grants = new ArrayList<RoleGrant>();
        try {
            for (var row : rows) {
                if (row.roleId() == null || row.roleId() <= 0 || row.roleCode() == null || row.roleCode().length == 0
                    || row.roleCode().length > 256
                    || (!"ALL".equals(row.roleDataScope()) && !"SELF".equals(row.roleDataScope()))
                    || row.roleEnabled() == null || (row.roleEnabled() != 0 && row.roleEnabled() != 1)
                    || row.rolePermissionsJson() == null || row.roleRevision() == null || row.roleRevision() <= 0) {
                    throw new TenantLifecycleFenceException("企业角色原事实校验失败");
                }
                String roleCode = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(row.roleCode())).toString();
                var code = ByteBuffer.wrap(row.roleCode());
                if (!references.contains(code) || !roleIds.add(row.roleId()) || !roleCodes.add(code)) {
                    throw new TenantLifecycleFenceException("企业角色原事实校验失败");
                }
                var permissions = new ArrayList<String>();
                try (var parser = JSON.createParser(row.rolePermissionsJson())) {
                    if (parser.nextToken() != JsonToken.START_ARRAY) {
                        throw new TenantLifecycleFenceException("企业角色原事实校验失败");
                    }
                    JsonToken token;
                    while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                        if (token != JsonToken.VALUE_STRING) {
                            throw new TenantLifecycleFenceException("企业角色原事实校验失败");
                        }
                        permissions.add(parser.getText());
                    }
                    if (parser.nextToken() != null) {
                        throw new TenantLifecycleFenceException("企业角色原事实校验失败");
                    }
                }
                grants.add(new RoleGrant(row.roleId(), roleCode, row.roleEnabled() == 1,
                    permissions, DataScope.valueOf(row.roleDataScope()), row.roleRevision()));
            }
        } catch (IOException invalid) {
            throw new TenantLifecycleFenceException("企业角色原事实校验失败");
        }
        if (!roleCodes.equals(references)) {
            throw new TenantLifecycleFenceException("企业角色引用与当前角色事实不一致");
        }
        return grants;
    }

    public record RoleGrant(Long roleId, String roleCode, boolean enabled, List<String> permissions, DataScope dataScope,
            Long revision) {
        public RoleGrant {
            permissions = List.copyOf(permissions);
        }
    }

    public record CurrentHomePermissions(String homeTenantCode, Long userId, List<RoleGrant> roles) {
        public CurrentHomePermissions {
            roles = List.copyOf(roles);
        }

        public Optional<ActionGrant> forAction(String permission) {
            var grantingRoles = roles.stream()
                .filter(role -> role.enabled() && role.permissions().contains(permission)).toList();
            if (grantingRoles.isEmpty()) return Optional.empty();
            var dataScope = grantingRoles.stream().anyMatch(role -> role.dataScope() == DataScope.ALL)
                ? DataScope.ALL : DataScope.SELF;
            return Optional.of(new ActionGrant(permission, grantingRoles, dataScope));
        }
    }

    /** 当前读取的动作授权事实，不是跨事务或跨SQL的授权证明。 */
    public record ActionGrant(String permission, List<RoleGrant> grantingRoles, DataScope dataScope) {
        public ActionGrant {
            grantingRoles = List.copyOf(grantingRoles);
        }
    }
}
