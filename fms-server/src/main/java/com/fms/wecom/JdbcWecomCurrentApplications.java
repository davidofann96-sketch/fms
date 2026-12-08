package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.AuthService;
import com.fms.auth.WecomSessionSourceVerifier;
import com.fms.auth.IdentityQualificationState;
import com.fms.auth.IdentityQualificationState.Domain;
import com.fms.auth.IdentityQualificationState.LockRequest;
import com.fms.auth.IdentityQualificationState.Mode;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.tenant.TenantTransactionWriteLock;
import com.fms.tenant.TenantWecomModuleGeneration;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Types;
import java.util.Base64;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;

/** 已登记入口的当前应用读取；不解析回调tenant，不读取秘密，不验证外部身份或签发会话。 */
public final class JdbcWecomCurrentApplications implements WecomLoginAttempts.CurrentApplications, WecomSessionSourceVerifier {
    static final String CONFIGURATION_SOURCE = "sql/templates/wecom_config_v1.sql";
    private static final Set<String> CONFIG_COLUMNS = Set.of("id","accounting_standard","carry_forward_method","config_json",
        "initialization_json","schema_version","create_time","update_time","period_obligation_revision");
    private static final Set<String> WECOM_COLUMNS = Set.of("id","corp_id","agent_id","redirect_uri","application_reference","source_identity_epoch","callback_reference",
        "secret_ref","verification_secret_ref","enabled","auto_sync","first_scan_mode","verify_mode","jwt_expires_hours",
        "refresh_expires_days","idle_timeout_hours","config_revision","schema_version","create_time","update_time");
    private final PrimaryTransactionContexts transactions;
    private final TenantTransactionWriteLock locks;
    private final TenantTableGroupProvisioner tables;
    private final SqlSessionTemplate sessions;
    private final DataSource identitySource;
    private final SecretReferences secrets;
    private final Map<String, RegisteredEntry> entries;

    JdbcWecomCurrentApplications(PrimaryTransactionContexts transactions, TenantTransactionWriteLock locks,
            TenantTableGroupProvisioner tables, SqlSessionTemplate sessions, SecretReferences secrets, List<RegisteredEntry> registered) {
        this(transactions,locks,tables,sessions,secrets,registered,
            sessions.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource());
    }

    JdbcWecomCurrentApplications(PrimaryTransactionContexts transactions, TenantTransactionWriteLock locks,
            TenantTableGroupProvisioner tables, SqlSessionTemplate sessions, SecretReferences secrets,
            List<RegisteredEntry> registered, DataSource identitySource) {
        this.transactions = Objects.requireNonNull(transactions);
        this.locks = Objects.requireNonNull(locks);
        this.tables = Objects.requireNonNull(tables);
        this.sessions = Objects.requireNonNull(sessions);
        this.identitySource = Objects.requireNonNull(identitySource);
        this.secrets = Objects.requireNonNull(secrets);
        var values = new HashMap<String, RegisteredEntry>();
        for (RegisteredEntry entry : List.copyOf(registered)) {
            if (values.putIfAbsent(entry.entryReference(), entry) != null) throw new IllegalArgumentException("企微可信入口登记重复");
        }
        entries = Map.copyOf(values);
    }

    RegisteredEntry noticeEntry(com.fms.notice.PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw unavailable();
        invocation.requireCurrentInvocation();
        String tenantCode = invocation.defaultTenantCode();
        if (tenantCode == null || tenantCode.isBlank() || "system".equalsIgnoreCase(tenantCode)) return null;
        var matched = entries.values().stream().filter(entry -> entry.tenantCode().equals(tenantCode)).toList();
        return matched.size() == 1 ? matched.getFirst() : null;
    }

    void prelockNotice(Connection connection, PrimaryTransactionContexts.CurrentTransaction supplied,
            com.fms.notice.PasswordExpirationReminderScheduler.TaskInvocation invocation, RegisteredEntry entry) {
        if (entry == null || noticeEntry(invocation) != entry) throw unavailable();
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, supplied, current);
            read.requireCurrent();
            requireMappedCurrent(read);
            String stable = entry.tenantCode().toUpperCase(Locale.ROOT);
            var mapper = sessions.getMapper(WecomCurrentApplicationMapper.class);
            require(stable.equals(text(one(read, () -> mapper.lockCode(stable)).key())));
            read.requireCurrent();
        } catch (RuntimeException failure) {
            throw unavailable();
        }
    }

    /** 核原会话来源，不根据当前默认应用、开关或普通配置修订推定失效。 */
    RegisteredEntry deliveryEntry(com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation) {
        if(invocation==null)throw unavailable();invocation.requireCurrentInvocation();
        var found=entries.values().stream().filter(entry -> entry.tenantId()==invocation.tenantId()
            && entry.tenantCode().equals(invocation.tenantCode())).toList();
        return found.size()==1?found.getFirst():null;
    }

    /** 本人偏好查询仅使用当前认证主体的本企业登记，不接受请求指定的企业。 */
    RegisteredEntry ownPreferenceEntry(com.fms.security.JwtUserPrincipal principal) {
        var authentication=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if(principal==null || authentication==null || !authentication.isAuthenticated()
                || authentication.getPrincipal()!=principal || principal.isCrossTenant()
                || !Objects.equals(principal.tenantCode(),principal.homeTenantCode())) throw unavailable();
        var found=entries.values().stream().filter(entry->entry.tenantCode().equals(principal.tenantCode())).toList();
        return found.size()==1?found.getFirst():null;
    }

    OwnPreferenceTables ownPreferenceTables(RegisteredEntry entry) {
        if(entry==null || entries.get(entry.entryReference())!=entry)throw unavailable();
        String hash=tables.currentCatalogSha256();require(hash!=null && hash.matches("[A-Fa-f0-9]{64}"));
        var definitions=tables.fixedEnterpriseTables(entry.tenantCode(),hash);
        String prefix=entry.tenantCode().toLowerCase(Locale.ROOT);
        return new OwnPreferenceTables(ownPreferenceTable(definitions,"user",prefix+"_user",hash,
                Set.of("user_id","username","enabled","deleted")),
            ownPreferenceTable(definitions,"employee",prefix+"_employee",hash,
                Set.of("id","user_id","wx_user_id","status")),hash);
    }

    private static String ownPreferenceTable(List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> definitions,
            String logical,String physical,String hash,Set<String> required) {
        var found=definitions.stream().filter(value->value!=null && logical.equals(value.logicalName())).toList();
        require(found.size()==1);var table=found.getFirst();
        require(physical.equals(table.physicalName()) && hash.equals(table.catalogSha256())
            && "sql/templates/p1_tenant_tables_template.sql".equals(table.definitionFile())
            && table.definitionSha256()!=null && table.definitionSha256().matches("[A-Fa-f0-9]{64}")
            && table.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name)
                .collect(Collectors.toSet()).containsAll(required));
        return table.physicalName();
    }

    void requireOwnPreferenceCatalog(OwnPreferenceTables value) {
        require(value!=null && value.catalogSha256().equals(tables.currentCatalogSha256()));
    }
    record OwnPreferenceTables(String user,String employee,String catalogSha256) { }

    void prelockDelivery(Connection connection,PrimaryTransactionContexts.CurrentTransaction supplied,
            com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation,RegisteredEntry entry) {
        if(entry==null || deliveryEntry(invocation)!=entry)throw unavailable();
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,supplied,current);requireMappedCurrent(read);
            String stable=entry.tenantCode().toUpperCase(Locale.ROOT);
            var mapper=sessions.getMapper(WecomCurrentApplicationMapper.class);
            require(stable.equals(text(one(read,() -> mapper.lockCode(stable)).key())));
            read.requireCurrent();
        } catch(RuntimeException failure){throw unavailable();}
    }

    RegisteredEntry periodNoticeEntry(com.fms.period.AccountingPeriodCloseCoordinator.Command command) {
        if(command==null)throw unavailable();command.requireSourcePreparation();
        var found=entries.values().stream().filter(entry->entry.tenantId()==command.sourceTenantId()
            && entry.tenantCode().equals(command.sourceTenantCode())).toList();
        return found.size()==1?found.getFirst():null;
    }
    void prelockPeriodNotice(Connection connection,PrimaryTransactionContexts.CurrentTransaction supplied,
            com.fms.period.AccountingPeriodCloseCoordinator.Command command,RegisteredEntry entry) {
        if(entry==null || periodNoticeEntry(command)!=entry)throw unavailable();
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,supplied,current);requireMappedCurrent(read);
            String stable=entry.tenantCode().toUpperCase(Locale.ROOT);
            var mapper=sessions.getMapper(WecomCurrentApplicationMapper.class);
            require(stable.equals(text(one(read,()->mapper.lockCode(stable)).key())));read.requireCurrent();
        } catch(RuntimeException failure){throw unavailable();}
    }

    RegisteredEntry crossVoucherNoticeEntry(com.fms.audit.CrossTenantBusinessReadAuditService.CrossVoucherNoticePreparation candidate) {
        if(candidate==null)throw unavailable();
        var found=entries.values().stream().filter(entry->entry.tenantId()==candidate.sourceTenantId()
            && entry.tenantCode().equals(candidate.sourceTenantCode())).toList();
        return found.size()==1?found.getFirst():null;
    }
    void prelockCrossVoucherNotice(Connection connection,PrimaryTransactionContexts.CurrentTransaction supplied,
            com.fms.audit.CrossTenantBusinessReadAuditService.CrossVoucherNoticePreparation candidate,RegisteredEntry entry) {
        candidate.requireBound(connection,supplied);
        if(entry==null || crossVoucherNoticeEntry(candidate)!=entry)throw unavailable();
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,supplied,current);requireMappedCurrent(read);
            String stable=entry.tenantCode().toUpperCase(Locale.ROOT);
            var mapper=sessions.getMapper(WecomCurrentApplicationMapper.class);
            require(stable.equals(text(one(read,()->mapper.lockCode(stable)).key())));
            candidate.requireBound(connection,supplied);read.requireCurrent();
        } catch(RuntimeException failure){throw unavailable();}
    }
    @Override public Result verify(AuthService.WecomSessionSourceIntent intent, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied) {
        if (intent == null) throw unavailable();
        intent.requireBound(connection, supplied);
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, supplied, current);
            requireMappedCurrent(read);
            var entry = entries.get(intent.entryReference());
            if (entry == null || entry.tenantId() != intent.tenantId()
                    || !entry.tenantCode().equals(intent.tenantCode())) return Result.UNKNOWN;
            String originalPrefix = "wecom-app-v1:" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(entry.applicationReference().getBytes(StandardCharsets.UTF_8)) + ":";
            String originalApplication = intent.applicationReference();
            if (originalApplication == null || !originalApplication.startsWith(originalPrefix)
                    || !originalApplication.substring(originalPrefix.length()).matches("[1-9][0-9]*")) return Result.UNKNOWN;
            byte[] originalCorp = intent.sourceCorpId(), originalAgent = intent.sourceAgentId(), originalEpoch = intent.sourceIdentityEpoch();
            if (originalCorp == null || originalCorp.length == 0 || originalAgent == null || originalAgent.length == 0
                    || originalEpoch == null || originalEpoch.length != 16 || Arrays.equals(originalEpoch,new byte[16]))
                return Result.UNKNOWN;
            TableBinding source = tableBinding(entry, read);
            var mapper = sessions.getMapper(WecomCurrentApplicationMapper.class);
            var row = one(read, () -> mapper.lockSessionSource(source));
            singleton(row.id(), row.schema());
            byte[] currentCorp = binaryText(row.corpId()).getBytes(StandardCharsets.UTF_8);
            byte[] currentAgent = binaryText(row.agentId()).getBytes(StandardCharsets.UTF_8);
            String currentApplication = binaryText(row.applicationReference());
            UUID currentEpoch = identityEpoch(row.sourceIdentityEpoch());
            intent.requireBound(connection, supplied);
            requireMappedCurrent(read);
            require(source.catalogSha256().equals(tables.currentCatalogSha256()));
            if (currentEpoch == null) return Result.UNKNOWN;
            byte[] currentEpochBytes = ByteBuffer.allocate(16).putLong(currentEpoch.getMostSignificantBits())
                .putLong(currentEpoch.getLeastSignificantBits()).array();
            if (!Arrays.equals(originalEpoch, currentEpochBytes)) return Result.UNKNOWN;
            if (!entry.applicationReference().equals(currentApplication)
                    || !Arrays.equals(originalCorp, currentCorp) || !Arrays.equals(originalAgent, currentAgent)) return Result.UNKNOWN;
            return Result.VALID;
        } catch (RuntimeException unproven) {
            return Result.UNKNOWN;
        }
    }

    @Override public WecomLoginAttempts.ApplicationBinding resolve(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference) {
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, supplied, current);
            read.requireCurrent();
            var result = resolveCurrent(read,entryReference);
            read.requireCurrent();
            return result==null?null:result.binding();
        } catch (RuntimeException failure) {
            throw unavailable();
        }
    }

    @Override public WecomLoginAttempts.AuthorizationApplication resolveForAuthorization(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference, WecomConfigurationRegistrations registrations) {
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,supplied,current);read.requireCurrent();
            var result=resolveCurrent(read,entryReference);read.requireCurrent();
            if(result==null)return null;
            String uri=Objects.requireNonNull(registrations).callbackFor(result.entry());
            var target=new WecomLoginAttempts.AuthorizationApplication(result.binding(),result.corpId(),result.agentId(),uri);
            read.requireCurrent();return target;
        } catch(RuntimeException failure) {throw unavailable();}
    }

    @Override public WecomLoginAttempts.ExchangeApplication resolveForExchange(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference, WecomConfigurationRegistrations registrations) {
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, supplied, current); read.requireCurrent();
            var result = resolveCurrent(read, entryReference); read.requireCurrent();
            if (result == null) return null;
            Objects.requireNonNull(registrations).callbackFor(result.entry());
            var target = new WecomLoginAttempts.ExchangeApplication(result.binding(), result.entry(), result.corpId(),
                result.agentId(), result.secretReference());
            read.requireCurrent(); return target;
        } catch (RuntimeException failure) { throw unavailable(); }
    }

    private ResolvedApplication resolveCurrent(SourceRead read, String entryReference) {
        return resolveCurrent(read,entryReference,null);
    }

    /** 只判断已核本人是否还有可能使用扫码恢复，不签发身份或向调用方披露其他企业。 */
    public boolean hasPossibleRecoveryBinding(AuthService.WecomRecoverySourceIntent intent, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        intent.requireBound(connection, original);
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, original, current);
            requireMappedCurrent(read);
            String catalog = tables.currentCatalogSha256();
            require(catalog != null && catalog.matches("[A-Fa-f0-9]{64}"));
            var candidates = intent.memberCompanies();
            var sources = new java.util.StringJoiner(" UNION ALL ");
            for (var candidate : candidates.entrySet()) {
                String code = candidate.getValue();
                TenantCodeValidator.requireValid(code);
                require(!"system".equalsIgnoreCase(code) && candidate.getKey() > 0);
                String prefix = code.toLowerCase(Locale.ROOT);
                var definitions = tables.fixedEnterpriseTables(code, catalog);
                String user = ownPreferenceTable(definitions, "user", prefix + "_user", catalog,
                    Set.of("user_id", "username", "enabled", "deleted"));
                String employee = ownPreferenceTable(definitions, "employee", prefix + "_employee", catalog,
                    Set.of("user_id", "status", "wx_user_id"));
                String config = definition(definitions, "tenant_config", prefix + "_tenant_config",
                    "sql/templates/tenant_config_v1.sql", catalog, CONFIG_COLUMNS).physicalName();
                String app = definition(definitions, "wecom_config", prefix + "_wecom_config",
                    CONFIGURATION_SOURCE, catalog, WECOM_COLUMNS).physicalName();
                sources.add("""
                    SELECT %d tenant_id, u.user_id, u.username, u.enabled, u.deleted,
                        CASE WHEN EXISTS (SELECT 1 FROM `%s` e WHERE e.user_id=u.user_id AND
                              (e.status NOT IN (0,1) OR e.status IS NULL OR
                               (e.status=1 AND e.wx_user_id IS NOT NULL AND e.wx_user_id NOT REGEXP '[^[:space:]]')))
                             THEN NULL
                             ELSE EXISTS (SELECT 1 FROM `%s` e WHERE e.user_id=u.user_id AND e.status=1 AND e.wx_user_id IS NOT NULL)
                        END has_employee,
                        (SELECT CASE WHEN COUNT(*)=1 AND MIN(id)=1 AND BINARY MIN(schema_version)=BINARY '1'
                            THEN MAX(CAST(config_json AS CHAR CHARACTER SET utf8mb4)) END FROM `%s`) modules,
                        (SELECT CASE WHEN COUNT(*)=1 AND MIN(id)=1 AND BINARY MIN(schema_version)=BINARY '1'
                            THEN MIN(enabled) END FROM `%s`) app_enabled
                    FROM recovery_owner o JOIN `%s` u ON u.user_id=o.user_id
                    """.formatted(candidate.getKey(), employee, employee, config, app, user));
            }
            // 企业列表仅用来确定正式表名。一个普通SELECT在同一读视图重取全部成员与绑定，新增来源不能误判为无渠道。
            if (sources.length() == 0) {
                sources.add("SELECT NULL tenant_id,NULL user_id,NULL username,NULL enabled,NULL deleted,"
                    + "NULL has_employee,NULL modules,NULL app_enabled WHERE FALSE");
            }
            String sql = """
                WITH recovery_owner AS (SELECT user_id FROM platform_identity_user WHERE user_id=?)
                SELECT m.tenant_id,m.enabled,m.deleted,t.tenant_code,t.status,
                      (f.tenant_id=t.id AND BINARY f.tenant_code=BINARY t.tenant_code AND BINARY f.status=BINARY t.status
                       AND BINARY f.fence_key=BINARY CONCAT('tenant:',t.tenant_code)
                       AND r.tenant_id=t.id AND BINARY r.tenant_code=BINARY t.tenant_code AND r.retired_at IS NULL
                       AND (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                            WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL)=1) lifecycle_ok,
                      (s.user_id=m.user_id AND BINARY s.username=BINARY m.login_username AND s.enabled=1 AND s.deleted=0) user_ok,
                      s.has_employee,s.modules,s.app_enabled
                FROM recovery_owner o JOIN identity_tenant_member m ON m.user_id=o.user_id
                LEFT JOIN tenant t ON t.id=m.tenant_id
                LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=t.tenant_code
                LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
                LEFT JOIN (%s) s ON s.tenant_id=m.tenant_id AND s.user_id=o.user_id
                """.formatted(sources);
            boolean possible = false;
            boolean unknown = false;
            var seen = new java.util.HashSet<Long>();
            try (var query = connection.prepareStatement(sql)) {
                query.setLong(1, intent.userId());
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        long id = rows.getLong(1);
                        require(!rows.wasNull() && id > 0 && seen.add(id));
                        try {
                            int enabled = recoveryFlag(rows, 2), deleted = recoveryFlag(rows, 3);
                            if (enabled == 0 || deleted == 1) continue;
                            require(recoveryFlag(rows, 6) == 1);
                            String status = rows.getString(5);
                            if ("disabled".equals(status)) continue;
                            require("enabled".equals(status) && Objects.equals(candidates.get(id), rows.getString(4)));
                            require(recoveryFlag(rows, 7) == 1);
                            if (recoveryFlag(rows, 8) == 0) continue;
                            if (!TenantWecomModuleGeneration.readModuleFacts(rows.getString(9)).enabled()) continue;
                            if (recoveryFlag(rows, 10) == 1) possible = true;
                        } catch (IllegalStateException | com.fms.common.exception.BusinessException invalidSource) {
                            unknown = true;
                        }
                    }
                    require(rows.getWarnings() == null && query.getWarnings() == null);
                }
            }
            require(catalog.equals(tables.currentCatalogSha256()));
            intent.requireBound(connection, original);
            require(possible || !unknown);
            return possible;
        } catch (java.sql.SQLException invalid) {
            throw unavailable();
        }
    }

    private static int recoveryFlag(java.sql.ResultSet rows, int column) throws java.sql.SQLException {
        int value = rows.getInt(column);
        require(!rows.wasNull() && (value == 0 || value == 1));
        return value;
    }

    /** 普通恢复的原A应用与当前home B共用一个已认证主事务，固定按编码顺序取得双方生命周期锁。 */
    public RecoverySourceWindow lockRecoverySource(AuthService.WecomRecoverySourceIntent intent,Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        if(intent==null)throw unavailable();intent.requireBound(connection,original);
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,original,current);requireMappedCurrent(read);
            RegisteredEntry entry=entries.get(intent.entryReference());
            if(entry==null)throw unavailable();
            String home=intent.homeTenantCode();
            if(home!=null) {
                TenantCodeValidator.requireValid(home);
                require(!"system".equalsIgnoreCase(home));
                if(home.equalsIgnoreCase(entry.tenantCode()))require(home.equals(entry.tenantCode()));
            }
            var codes=new java.util.TreeMap<String,String>();
            codes.put(entry.tenantCode().toUpperCase(Locale.ROOT),entry.tenantCode());
            if(home!=null) {
                String previous=codes.putIfAbsent(home.toUpperCase(Locale.ROOT),home);
                require(previous==null || previous.equals(home));
            }
            var mapper=sessions.getMapper(WecomCurrentApplicationMapper.class);
            for(String stable:codes.keySet())require(stable.equals(text(one(read,() -> mapper.lockCode(stable)).key())));
            var ids=new java.util.HashMap<String,Long>();
            for(String code:codes.values()) {
                String key=TenantLifecycleFenceRepository.keyFor(code);
                var row=one(read,() -> mapper.lockLifecycle(key));
                long id=number(row.fenceId());
                require(key.equals(text(row.key())) && id==number(row.registryId())
                    && code.equals(text(row.fenceCode())) && code.equals(text(row.registryCode()))
                    && "enabled".equals(text(row.status())) && typed(row.retiredAt(),Types.TIMESTAMP)==null);
                Object count=typed(row.activeIdentityCount(),Types.BIGINT);
                require(Long.valueOf(1).equals(count) || BigInteger.ONE.equals(count));
                var directory=one(read,() -> mapper.directory(id));
                require(id==number(directory.id()) && code.equals(text(directory.code())) && "enabled".equals(text(directory.status())));
                ids.put(code,id);
            }
            require(Long.valueOf(entry.tenantId()).equals(ids.get(entry.tenantCode())));
            locks.lock(entry.tenantCode());read.requireCurrent();
            var window=new IdentityQualificationState(transactions).lock(connection,original,
                List.of(new LockRequest(Domain.publicIdentity(),Mode.READ),new LockRequest(Domain.tenant(entry.tenantId()),Mode.READ)));
            boolean transferred=false;
            try {
                var pub=window.capture(Domain.publicIdentity());var tenant=window.capture(Domain.tenant(entry.tenantId()));
                require(window.unchanged(IdentityQualificationState.Target.tenantCommon(Domain.tenant(entry.tenantId())),tenant));
                var table=tableBinding(entry,read);
                var moduleRow=one(read,() -> mapper.lockModules(table));singleton(moduleRow.id(),moduleRow.schema());
                require("JSON".equalsIgnoreCase(moduleRow.json().typeName()));
                Object json=typed(moduleRow.json(),Types.LONGVARCHAR,Types.VARCHAR,Types.OTHER);require(json instanceof String);
                var module=TenantWecomModuleGeneration.readModuleFacts((String)json);require(module.enabled());
                var app=one(read,() -> mapper.lockApplication(table));singleton(app.id(),app.schema());require(flag(app.enabled()));
                String corp=binaryText(app.corpId()),agent=binaryText(app.agentId());
                require(entry.applicationReference().equals(binaryText(app.applicationReference()))
                    && entry.callbackReference().equals(binaryText(app.callbackReference())));
                String secret=binaryText(app.secretReference());long revision=number(app.revision());
                UUID epoch=identityEpoch(app.sourceIdentityEpoch());require(epoch!=null && secrets.available(entry,corp,agent,secret));
                String appRef="wecom-app-v1:"+Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(entry.applicationReference().getBytes(StandardCharsets.UTF_8))+":"+module.generation();
                byte[] epochBytes=ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits()).array();
                require(table.catalogSha256().equals(tables.currentCatalogSha256()));intent.requireBound(connection,original);read.requireCurrent();
                var result=new RecoverySourceWindow(this,intent,connection,original,entry,home==null?null:ids.get(home),home,
                    appRef,epochBytes,revision,pub,tenant,window,table.catalogSha256());
                transferred=true;return result;
            } finally {if(!transferred)window.close();}
        } catch(RuntimeException failure){throw unavailable();}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RecoverySourceWindow implements AutoCloseable {
        private final JdbcWecomCurrentApplications issuer;
        private final AuthService.WecomRecoverySourceIntent intent;
        private final Connection connection;private final PrimaryTransactionContexts.CurrentTransaction original;
        private final RegisteredEntry entry;private final Long homeId;private final String homeCode,applicationReference,catalogSha;
        private final byte[] sourceEpoch;private final long configRevision;
        private final IdentityQualificationState.Baseline publicBaseline,tenantBaseline;
        private final IdentityQualificationState.Window window;private final Thread owner=Thread.currentThread();private boolean active=true;
        private RecoverySourceWindow(JdbcWecomCurrentApplications issuer,AuthService.WecomRecoverySourceIntent intent,Connection connection,
                PrimaryTransactionContexts.CurrentTransaction original,RegisteredEntry entry,Long homeId,String homeCode,
                String applicationReference,byte[] sourceEpoch,long configRevision,IdentityQualificationState.Baseline publicBaseline,
                IdentityQualificationState.Baseline tenantBaseline,IdentityQualificationState.Window window,String catalogSha) {
            this.issuer=issuer;this.intent=intent;this.connection=connection;this.original=original;this.entry=entry;
            this.homeId=homeId;this.homeCode=homeCode;this.applicationReference=applicationReference;this.sourceEpoch=sourceEpoch.clone();
            this.configRevision=configRevision;this.publicBaseline=publicBaseline;this.tenantBaseline=tenantBaseline;this.window=window;this.catalogSha=catalogSha;
        }
        public void requireBound(Connection expected,PrimaryTransactionContexts.CurrentTransaction current) {
            if(!active || Thread.currentThread()!=owner || expected!=connection || current==null)throw unavailable();
            intent.requireBound(connection,current);original.assertBound(connection);current.assertBound(connection);
            if(!catalogSha.equals(issuer.tables.currentCatalogSha256()) || !entry.entryReference().equals(intent.entryReference())
                    || !Objects.equals(homeCode,intent.homeTenantCode()))throw unavailable();
        }
        private void requireCurrent(){requireBound(connection,original);}
        public long sourceTenantId(){requireCurrent();return entry.tenantId();}
        public String sourceTenantCode(){requireCurrent();return entry.tenantCode();}
        public Long homeTenantId(){requireCurrent();return homeId;}
        public String homeTenantCode(){requireCurrent();return homeCode;}
        public String entryReference(){requireCurrent();return entry.entryReference();}
        public String applicationReference(){requireCurrent();return applicationReference;}
        public byte[] sourceIdentityEpoch(){requireCurrent();return sourceEpoch.clone();}
        public long configRevision(){requireCurrent();return configRevision;}
        public IdentityQualificationState.Baseline publicBaseline(){requireCurrent();return publicBaseline;}
        public IdentityQualificationState.Baseline tenantBaseline(){requireCurrent();return tenantBaseline;}
        @Override public void close(){if(active){requireCurrent();active=false;window.close();}}
        @Override public String toString(){return "RecoverySourceWindow[受控恢复来源]";}
    }

    @Override public WecomLoginAttempts.QualifiedApplication resolveQualified(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference,
            WecomConfigurationRegistrations registrations, Mode mode) {
        try {
            return resolveQualifiedApplication(connection, supplied, entryReference, registrations, mode);
        } catch (RuntimeException failure) {
            throw unavailable();
        }
    }

    /** 配置不可核时保留站内通知；数据库或事务异常继续交原调用者处理。 */
    WecomLoginAttempts.QualifiedApplication resolveQualifiedNotice(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference) {
        try {
            return resolveQualifiedApplication(connection, supplied, entryReference, null, Mode.READ);
        } catch (WecomConfigurationFailure unavailable) {
            supplied.assertBound(connection);
            return null;
        }
    }

    private WecomLoginAttempts.QualifiedApplication resolveQualifiedApplication(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, String entryReference,
            WecomConfigurationRegistrations registrations, Mode mode) {
        ResolvedApplication result = null;
        boolean transferred = false;
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection,supplied,current); read.requireCurrent();
            result = resolveCurrent(read,entryReference,Objects.requireNonNull(mode));
            if (result == null) return null;
            WecomLoginAttempts.ExchangeApplication exchange = null;
            if (registrations != null) {
                registrations.callbackFor(result.entry());
                exchange = new WecomLoginAttempts.ExchangeApplication(result.binding(),result.entry(),result.corpId(),result.agentId(),result.secretReference());
            }
            read.requireCurrent();
            var qualified = new WecomLoginAttempts.QualifiedApplication(result.binding(),exchange,result.qualifications(),result.sessionPolicy());
            transferred = true;
            return qualified;
        } finally { if (!transferred && result != null) result.qualifications().close(); }
    }

    WecomLoginAttempts.QualifiedApplication resolveNoticeInLockedTenant(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied,
            com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope scope) {
        scope.requireFixedEventConnection(connection);
        var found = entries.values().stream().filter(entry -> Long.valueOf(entry.tenantId()).equals(scope.getTenantId())
            && entry.tenantCode().equals(scope.getTenantCode())).toList();
        if (found.size() != 1) return null;
        ResolvedApplication result = null;
        boolean transferred = false;
        try (var current = transactions.requireCurrent()) {
            var read = new SourceRead(connection, supplied, current);
            var entry = found.getFirst();
            requireMappedCurrent(read);
            result = resolveApplication(read, entry, tableBinding(entry, read), sessions.getMapper(WecomCurrentApplicationMapper.class), Mode.READ, null);
            if (result == null) return null;
            scope.requireFixedEventConnection(connection);
            var qualified = new WecomLoginAttempts.QualifiedApplication(result.binding(), null, result.qualifications(), result.sessionPolicy());
            transferred = true;
            return qualified;
        } finally { if (!transferred && result != null) result.qualifications().close(); }
    }

    /** 只接受原协议完成回调中已消费的身份，冻结同一应用配置，不签发成员资格。 */
    FirstScanSnapshot freezeFirstScan(WecomLoginAttempts.VerifiedWecomIdentity identity, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        try (var current=transactions.requireCurrent()) {
            if(identity==null)throw unavailable();
            identity.requireConsumedIn(identitySource,connection,original);
            var read=new SourceRead(connection,original,current);read.requireCurrent();
            var snapshot=readFirstScan(read,identity);
            require(snapshot.tenantId()==identity.tenantId() && snapshot.tenantCode().equals(identity.tenantCode())
                && snapshot.applicationReference().equals(identity.applicationReference())
                && snapshot.configRevision()==identity.configRevision()
                && Arrays.equals(snapshot.corpId(),identity.sourceCorpId())
                && Arrays.equals(snapshot.agentId(),identity.sourceAgentId())
                && Arrays.equals(snapshot.sourceIdentityEpoch(),identity.sourceIdentityEpoch()));
            identity.requireConsumedIn(identitySource,connection,original);read.requireCurrent();
            return snapshot;
        } catch (RuntimeException failure) { throw unavailable(); }
    }

    /** 后续原尝试受控事务只能重核快照，不能借当前默认应用补造旧尝试来源。 */
    void revalidateFirstScan(FirstScanSnapshot original, WecomLoginAttempts.VerifiedWecomIdentity identity, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction transaction) {
        try (var current=transactions.requireCurrent()) {
            require(original!=null && original.issuer==this && identity!=null);
            identity.requireConsumedIn(identitySource,connection,transaction);
            var read=new SourceRead(connection,transaction,current);read.requireCurrent();
            var locked=readFirstScan(read,identity);
            require(original.sameFacts(locked));identity.requireConsumedIn(identitySource,connection,transaction);read.requireCurrent();
        } catch (RuntimeException failure) { throw unavailable(); }
    }

    private FirstScanSnapshot readFirstScan(SourceRead read,WecomLoginAttempts.VerifiedWecomIdentity identity) {
        identity.requireConsumedIn(identitySource,read.connection(),read.supplied());
        String entryReference=identity.entryReference(),wxUserId=identity.wxUserId();UUID attemptId=identity.attemptId();
        require(attemptId!=null && wxUserId!=null && !wxUserId.isBlank()
            && StandardCharsets.UTF_8.newEncoder().canEncode(wxUserId)
            && wxUserId.getBytes(StandardCharsets.UTF_8).length<=512);
        RegisteredEntry entry=entries.get(entryReference);
        require(entry!=null && entry.tenantId()==identity.tenantId() && entry.tenantCode().equals(identity.tenantCode()));
        String prefix="wecom-app-v1:"+Base64.getUrlEncoder().withoutPadding()
            .encodeToString(entry.applicationReference().getBytes(StandardCharsets.UTF_8))+":";
        String applicationReference=identity.applicationReference();
        require(applicationReference!=null && applicationReference.startsWith(prefix)
            && applicationReference.substring(prefix.length()).matches("[1-9][0-9]*"));
        var binding=tableBinding(entry,read);
        var application=one(read,() -> sessions.getMapper(WecomCurrentApplicationMapper.class).lockApplication(binding));
        singleton(application.id(),application.schema());
        UUID epoch=identityEpoch(application.sourceIdentityEpoch());
        require(flag(application.enabled()) && epoch!=null && number(application.revision())==identity.configRevision()
            && entry.applicationReference().equals(binaryText(application.applicationReference()))
            && entry.callbackReference().equals(binaryText(application.callbackReference()))
            && Arrays.equals(binaryText(application.corpId()).getBytes(StandardCharsets.UTF_8),identity.sourceCorpId())
            && Arrays.equals(binaryText(application.agentId()).getBytes(StandardCharsets.UTF_8),identity.sourceAgentId()));
        var row=one(read,() -> sessions.getMapper(WecomCurrentApplicationMapper.class).lockFirstScan(binding));
        singleton(row.id(),row.schema());
        WecomFirstScanMode firstMode;
        WecomVerifyMode verifyMode;
        try {
            firstMode=WecomFirstScanMode.valueOf(text(row.firstScanMode()));
            String verify=nullableText(row.verifyMode());verifyMode=verify==null?null:WecomVerifyMode.valueOf(verify);
        } catch (IllegalArgumentException invalid) { throw unavailable(); }
        String reference=nullableBinaryText(row.verificationReference());
        if(verifyMode==WecomVerifyMode.enterprise_code)require(reference!=null);
        byte[] epochBytes=ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits()).array();
        require(Arrays.equals(epochBytes,identity.sourceIdentityEpoch()));
        identity.requireConsumedIn(identitySource,read.connection(),read.supplied());
        read.requireCurrent();
        return new FirstScanSnapshot(this,entry.tenantId(),entry.tenantCode(),entryReference,
            applicationReference,entry.applicationReference(),identity.sourceCorpId(),identity.sourceAgentId(),epochBytes,identity.configRevision(),
            firstMode,verifyMode,reference,attemptId,wxUserId);
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    static final class FirstScanSnapshot {
        private final JdbcWecomCurrentApplications issuer;
        private final long tenantId,configRevision;
        private final String tenantCode,entryReference,applicationReference,registeredApplicationReference,verificationReference,wxUserId;
        private final byte[] corpId,agentId,sourceIdentityEpoch;
        private final WecomFirstScanMode firstScanMode;
        private final WecomVerifyMode verifyMode;
        private final UUID attemptId;
        private FirstScanSnapshot(JdbcWecomCurrentApplications issuer,long tenantId,String tenantCode,String entryReference,
                String applicationReference,String registeredApplicationReference,byte[] corpId,byte[] agentId,byte[] sourceIdentityEpoch,long configRevision,
                WecomFirstScanMode firstScanMode,WecomVerifyMode verifyMode,String verificationReference,UUID attemptId,String wxUserId) {
            this.issuer=issuer;this.tenantId=tenantId;this.tenantCode=tenantCode;this.entryReference=entryReference;
            this.applicationReference=applicationReference;this.registeredApplicationReference=registeredApplicationReference;
            this.corpId=corpId.clone();this.agentId=agentId.clone();
            this.sourceIdentityEpoch=sourceIdentityEpoch.clone();this.configRevision=configRevision;this.firstScanMode=firstScanMode;
            this.verifyMode=verifyMode;this.verificationReference=verificationReference;this.attemptId=attemptId;this.wxUserId=wxUserId;
        }
        long tenantId(){return tenantId;} String tenantCode(){return tenantCode;}
        String entryReference(){return entryReference;} String applicationReference(){return applicationReference;}
        String registeredApplicationReference(){return registeredApplicationReference;}
        byte[] corpId(){return corpId.clone();} byte[] agentId(){return agentId.clone();}
        byte[] sourceIdentityEpoch(){return sourceIdentityEpoch.clone();} long configRevision(){return configRevision;}
        WecomFirstScanMode firstScanMode(){return firstScanMode;} WecomVerifyMode verifyMode(){return verifyMode;}
        String verificationReference(){return verificationReference;} UUID attemptId(){return attemptId;}
        byte[] wxUserId(){return wxUserId.getBytes(StandardCharsets.UTF_8);}
        private boolean sameFacts(FirstScanSnapshot other) {
            return other!=null && issuer==other.issuer && tenantId==other.tenantId && configRevision==other.configRevision
                && tenantCode.equals(other.tenantCode) && entryReference.equals(other.entryReference)
                && applicationReference.equals(other.applicationReference) && registeredApplicationReference.equals(other.registeredApplicationReference)
                && Arrays.equals(corpId,other.corpId)
                && Arrays.equals(agentId,other.agentId) && Arrays.equals(sourceIdentityEpoch,other.sourceIdentityEpoch)
                && firstScanMode==other.firstScanMode && verifyMode==other.verifyMode
                && Objects.equals(verificationReference,other.verificationReference)
                && attemptId.equals(other.attemptId) && wxUserId.equals(other.wxUserId);
        }
        @Override public String toString(){return "FirstScanSnapshot[原首次验证受控来源]";}
    }

    /** 在原事务中区分渠道已关闭与无法核实，供偏好读取和投递使用。 */
    NoticeChannelResolution resolveNoticeChannel(Connection connection,PrimaryTransactionContexts.CurrentTransaction supplied,
            RegisteredEntry entry) {
        if(entry==null || entries.get(entry.entryReference())!=entry)throw unavailable();
        var reason=new NoticeChannelReason();ResolvedApplication result=null;boolean transferred=false;
        try(var current=transactions.requireCurrent()) {
            var read=new SourceRead(connection,supplied,current);read.requireCurrent();
            result=resolveCurrent(read,entry.entryReference(),Mode.READ,reason);
            if(result==null)return new NoticeChannelResolution(reason.value,null);
            var qualified=new WecomLoginAttempts.QualifiedApplication(result.binding(),null,result.qualifications(),result.sessionPolicy());
            read.requireCurrent();transferred=true;
            return new NoticeChannelResolution(WecomNoticeBindingService.OwnChannelAvailability.AVAILABLE,qualified);
        } finally {if(!transferred && result!=null)result.qualifications().close();}
    }

    private static final class NoticeChannelReason {
        private WecomNoticeBindingService.OwnChannelAvailability value=WecomNoticeBindingService.OwnChannelAvailability.UNKNOWN;
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record NoticeChannelResolution(WecomNoticeBindingService.OwnChannelAvailability availability,
            WecomLoginAttempts.QualifiedApplication qualified) implements AutoCloseable {
        @Override public void close(){if(qualified!=null)qualified.close();}
        @Override public String toString(){return "企微通知渠道当前来源";}
    }

    private ResolvedApplication resolveCurrent(SourceRead read, String entryReference, Mode qualificationMode) {
        return resolveCurrent(read,entryReference,qualificationMode,null);
    }

    private ResolvedApplication resolveCurrent(SourceRead read, String entryReference, Mode qualificationMode,
            NoticeChannelReason channelReason) {
            RegisteredEntry entry = entries.get(entryReference);
            if (entry == null) return null;
            TableBinding source = tableBinding(entry,read);
            var mapper = sessions.getMapper(WecomCurrentApplicationMapper.class);
            requireMappedCurrent(read);
            read.requireCurrent();
            String stable = entry.tenantCode().toUpperCase(Locale.ROOT);
            require(stable.equals(text(one(read,() -> mapper.lockCode(stable)).key())));
            String key = TenantLifecycleFenceRepository.keyFor(entry.tenantCode());
            var lifecycle = one(read,() -> mapper.lockLifecycle(key));
                require(key.equals(text(lifecycle.key())) && entry.tenantId()==number(lifecycle.fenceId())
                    && entry.tenantId()==number(lifecycle.registryId()) && entry.tenantCode().equals(text(lifecycle.fenceCode()))
                    && entry.tenantCode().equals(text(lifecycle.registryCode())));
                require(typed(lifecycle.retiredAt(),Types.TIMESTAMP)==null);
                Object count = typed(lifecycle.activeIdentityCount(),Types.BIGINT);
                require(Long.valueOf(1).equals(count) || BigInteger.ONE.equals(count));
            String status = text(lifecycle.status());
            require("enabled".equals(status) || "disabled".equals(status));
            directory(read,mapper, entry, status);
            if (!"enabled".equals(status)) return null;
            locks.lock(entry.tenantCode());
            read.requireCurrent();
            // 身份/状态由已持有的围栏和注册锁保护；目录不加共享锁，避免与写者的JVM及配置锁反序。
            directory(read,mapper, entry, status);
            return resolveApplication(read, entry, source, mapper, qualificationMode, channelReason);
    }

    private ResolvedApplication resolveApplication(SourceRead read, RegisteredEntry entry, TableBinding source,
            WecomCurrentApplicationMapper mapper, Mode qualificationMode, NoticeChannelReason channelReason) {
            IdentityQualificationState.Window qualifications = qualificationMode == null ? null
                : new IdentityQualificationState(transactions).lock(read.connection,read.supplied,
                    List.of(new LockRequest(Domain.publicIdentity(),qualificationMode),new LockRequest(Domain.tenant(entry.tenantId()),qualificationMode)));
            boolean transferred = false;
            try {
            var moduleRow = one(read,() -> mapper.lockModules(source));
            singleton(moduleRow.id(),moduleRow.schema());
            require("JSON".equalsIgnoreCase(moduleRow.json().typeName()));
            Object json = typed(moduleRow.json(),Types.LONGVARCHAR,Types.VARCHAR,Types.OTHER);
            require(json instanceof String);
            var module = TenantWecomModuleGeneration.readModuleFacts((String)json);
            if (!module.enabled()) {
                if(channelReason!=null)channelReason.value=WecomNoticeBindingService.OwnChannelAvailability.MODULE_DISABLED;
                return null;
            }
            var app = one(read,() -> mapper.lockApplication(source));
            singleton(app.id(),app.schema());
            if (!flag(app.enabled())) {
                if(channelReason!=null)channelReason.value=WecomNoticeBindingService.OwnChannelAvailability.APP_DISABLED;
                return null;
            }
            var configuration = new ApplicationConfiguration(binaryText(app.corpId()),binaryText(app.agentId()),
                binaryText(app.applicationReference()),binaryText(app.callbackReference()),binaryText(app.secretReference()),number(app.revision()));
            UUID sourceEpoch=identityEpoch(app.sourceIdentityEpoch());
            if(sourceEpoch==null)return null;
            var policy=new WecomSessionPolicy(integer(app.jwtExpiresHours()),integer(app.refreshExpiresDays()),integer(app.idleTimeoutHours()));
            require(entry.applicationReference().equals(configuration.applicationReference())
                && entry.callbackReference().equals(configuration.callbackReference()));
            read.requireCurrent();
            if (!secrets.available(entry,configuration.corpId(),configuration.agentId(),configuration.secretReference())) {
                if(channelReason!=null)channelReason.value=WecomNoticeBindingService.OwnChannelAvailability.UNAVAILABLE;
                return null;
            }
            read.requireCurrent();
            require(source.catalogSha256().equals(tables.currentCatalogSha256()));
            String binding = "wecom-app-v1:" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(entry.applicationReference().getBytes(StandardCharsets.UTF_8)) + ":" + module.generation();
            var identity=new WecomLoginAttempts.ApplicationBinding(entry.tenantId(),entry.entryReference(),binding,
                entry.callbackReference(),configuration.revision(),sourceEpoch);
            var result = new ResolvedApplication(identity,entry,configuration.corpId(),configuration.agentId(),configuration.secretReference(),qualifications,policy);
            transferred = true;
            return result;
            } finally { if (!transferred && qualifications != null) qualifications.close(); }
    }

    private TableBinding tableBinding(RegisteredEntry entry, SourceRead read) {
        String hash = tables.currentCatalogSha256();
        require(hash != null && hash.matches("[A-Fa-f0-9]{64}"));
        var definitions = tables.fixedEnterpriseTables(entry.tenantCode(),hash);
        String prefix = entry.tenantCode().toLowerCase(Locale.ROOT);
        var config = definition(definitions,"tenant_config",prefix+"_tenant_config","sql/templates/tenant_config_v1.sql",hash,CONFIG_COLUMNS);
        var wecom = definition(definitions,"wecom_config",prefix+"_wecom_config",CONFIGURATION_SOURCE,hash,WECOM_COLUMNS);
        return new TableBinding(config.physicalName(),wecom.physicalName(),hash,read);
    }

    private static TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor definition(
            List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> all, String name, String physical,
            String source, String hash, Set<String> columns) {
        require(all != null);
        var found = all.stream().filter(d -> d != null && name.equals(d.logicalName())).toList();
        require(found.size()==1);
        var value = found.getFirst();
        require(physical.equals(value.physicalName()) && source.equals(value.definitionFile()) && hash.equals(value.catalogSha256())
            && value.definitionSha256()!=null && value.definitionSha256().matches("[A-Fa-f0-9]{64}")
            && value.columns().size()==columns.size()
            && value.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).collect(Collectors.toSet()).equals(columns));
        return value;
    }

    private void directory(SourceRead read, WecomCurrentApplicationMapper mapper, RegisteredEntry entry, String status) {
        var row = one(read,() -> mapper.directory(entry.tenantId()));
        require(entry.tenantId()==number(row.id()) && entry.tenantCode().equals(text(row.code())) && status.equals(text(row.status())));
    }

    private <T> T one(SourceRead read, Supplier<List<T>> query) {
        requireMappedCurrent(read);
        List<T> rows = query.get();
        requireMappedCurrent(read);
        require(rows!=null && rows.size()==1 && rows.getFirst()!=null);
        return rows.getFirst();
    }

    private void requireMappedCurrent(SourceRead read) {
        read.requireCurrent();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        require(environment!=null && environment.getTransactionFactory() instanceof SpringManagedTransactionFactory
            && sessions.getExecutorType()==ExecutorType.SIMPLE
            && sessions.getSqlSessionFactory().getConfiguration().getInterceptors().stream()
                .anyMatch(i -> i.getClass()==WecomCurrentApplicationWarnings.class)
            && DataSourceUtils.isConnectionTransactional(read.connection(),environment.getDataSource()));
        Connection mapped = sessions.getConnection();
        read.supplied().assertBound(mapped);
        read.current().assertBound(mapped);
    }

    private static void singleton(Value id, Value schema) {
        require(number(id)==1 && "1".equals(text(schema)));
    }

    private static long number(Value source) {
        Object value = typed(source,Types.BIGINT);
        require(value instanceof Long && (Long)value>0);
        return (Long)value;
    }
    private static int integer(Value source) {
        Object value=typed(source,Types.INTEGER);require(value instanceof Integer);return (Integer)value;
    }

    private static String text(Value source) {
        Object value = typed(source,Types.CHAR,Types.VARCHAR,Types.LONGVARCHAR);
        require(value instanceof String);
        return validText((String)value);
    }

    private static String nullableText(Value source) {
        Object value=typed(source,Types.CHAR,Types.VARCHAR,Types.LONGVARCHAR);
        if(value==null)return null;
        require(value instanceof String);return validText((String)value);
    }

    private static UUID identityEpoch(Value source) {
        Object raw=typed(source,Types.BINARY,Types.VARBINARY);
        if(raw==null)return null;
        require(raw instanceof byte[] && ((byte[])raw).length==16);
        var value=ByteBuffer.wrap((byte[])raw);UUID epoch=new UUID(value.getLong(),value.getLong());
        require(!epoch.equals(new UUID(0,0)));return epoch;
    }

    private static String binaryText(Value source) {
        Object raw = typed(source,Types.BLOB,Types.LONGVARBINARY,Types.VARBINARY,Types.BINARY);
        require(raw instanceof byte[]);
        byte[] value = (byte[])raw;
        try {
            return validText(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString());
        } catch (java.nio.charset.CharacterCodingException invalid) { throw unavailable(); }
    }

    private static String nullableBinaryText(Value source) {
        Object raw=typed(source,Types.BLOB,Types.LONGVARBINARY,Types.VARBINARY,Types.BINARY);
        return raw==null?null:binaryText(source);
    }

    private static boolean flag(Value source) {
        Object value = typed(source,Types.TINYINT,Types.BIT,Types.BOOLEAN);
        if (value instanceof Boolean flag) return flag;
        require(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long);
        long number = ((Number)value).longValue();
        require(number==0 || number==1);
        return number==1;
    }

    private static Object typed(Value source, int... types) {
        require(source!=null);
        for (int type : types) if (source.sqlType()==type) return source.value();
        throw unavailable();
    }

    private static String validText(String value) {
        require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));
        return value;
    }
    private static void require(boolean value) { if (!value) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("当前企微应用不可用，请重新发起"); }

    record RegisteredEntry(long tenantId, String tenantCode, String entryReference, String applicationReference, String callbackReference) {
        RegisteredEntry {
            require(tenantId>0);
            TenantCodeValidator.requireValid(tenantCode);
            require(!"system".equalsIgnoreCase(tenantCode));
            validText(entryReference); validText(applicationReference); validText(callbackReference);
        }
        @Override public String toString() { return "RegisteredEntry[可信应用入口登记]"; }
    }
    /** 携带已核稳定企业/应用登记核本地引用归属；登记本身不签权限，不在此联网、解密或读取秘密明文。 */
    interface SecretReferences { boolean available(RegisteredEntry entry, String corpId, String agentId, String secretReference); }
    private record SourceRead(Connection connection, PrimaryTransactionContexts.CurrentTransaction supplied,
            PrimaryTransactionContexts.CurrentTransaction current) {
        void requireCurrent() { require(connection!=null && supplied!=null); supplied.assertBound(connection); current.assertBound(connection); }
        @Override public String toString() { return "SourceRead[原主事务读取]"; }
    }
    static final class TableBinding {
        private final String configTable, wecomTable, catalogSha256;
        private final SourceRead read;
        private TableBinding(String configTable, String wecomTable, String catalogSha256, SourceRead read) {
            this.configTable=configTable; this.wecomTable=wecomTable; this.catalogSha256=catalogSha256; this.read=read;
        }
        public String getConfigTable() { read.requireCurrent(); return configTable; }
        public String getWecomTable() { read.requireCurrent(); return wecomTable; }
        String catalogSha256() { return catalogSha256; }
        @Override public String toString() { return "TableBinding[原事务表来源]"; }
    }
    private record ApplicationConfiguration(String corpId, String agentId, String applicationReference, String callbackReference,
            String secretReference, long revision) {
        @Override public String toString() { return "ApplicationConfiguration[内部应用配置引用]"; }
    }
    private record ResolvedApplication(WecomLoginAttempts.ApplicationBinding binding, RegisteredEntry entry, String corpId, String agentId,
            String secretReference, IdentityQualificationState.Window qualifications,WecomSessionPolicy sessionPolicy) {
        @Override public String toString(){return "ResolvedApplication[本次应用来源]";}
    }
}
