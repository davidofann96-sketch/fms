package com.fms.auth;

import com.fms.tenant.TenantTableRouteService;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.stereotype.Service;

/** 仅追加本次已核实的本人改密事实。 */
@Service
final class PasswordChangeAuditWriter {
    private final TenantTableRouteService routes;
    private final SqlSessionTemplate sessions;

    PasswordChangeAuditWriter(TenantTableRouteService routes, SqlSessionTemplate sessions) {
        this.routes = Objects.requireNonNull(routes);
        this.sessions = Objects.requireNonNull(sessions);
    }

    void append(AuthService.PasswordChangeIntent intent) {
        try (var scope = routes.currentIdentityAuditAppend(intent)) {
            scope.requireSession(sessions);
            var mapper = sessions.getMapper(PasswordChangeAuditMapper.class);
            long eventId = scope.acceptAllocated(mapper.allocate(scope));
            var row = intent.row(eventId);
            scope.freeze(row);
            scope.confirmGuard(mapper.lockGuard(scope));
            scope.complete(mapper.append(scope, row));
        }
    }
}
