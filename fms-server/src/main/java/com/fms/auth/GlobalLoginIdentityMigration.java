package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.tenant.TenantAuditUpgradeCommand;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 原身份安装的全局用户名映射核心；不会从企业联系方式推导认证手机号或邮箱。 */
public final class GlobalLoginIdentityMigration {
    private GlobalLoginIdentityMigration() { }

    /** 只有原受控安装入口证明停写、备份、来源冻结及原连接后才能签发。 */
    public static final class ExecutionPermit implements AutoCloseable {
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final Runnable requireOwnerProof;
        private final java.util.function.BooleanSupplier previousTerminated;
        private boolean active = true;
        private ExecutionPermit(Connection connection, Runnable requireOwnerProof,
            java.util.function.BooleanSupplier previousTerminated) {
            this.connection=Objects.requireNonNull(connection); this.requireOwnerProof=Objects.requireNonNull(requireOwnerProof);
            this.previousTerminated=Objects.requireNonNull(previousTerminated);
        }
        private void require(Connection expected) {
            try {
                if(!active || owner!=Thread.currentThread() || expected!=connection || connection.isClosed()
                    || connection.getAutoCommit() || connection.isReadOnly()
                    || connection.getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED)throw invalid();
                requireOwnerProof.run();
            } catch(java.sql.SQLException failure){throw invalid();}
        }
        private boolean previousTerminated(){require(connection);return previousTerminated.getAsBoolean();}
        @Override public void close(){active=false;}
        @JsonValue @Override public String toString(){return "全局身份迁移原入口能力";}
    }

    /** 仅接收原身份迁移入口签出的当前窗口证明，不接受调用方提供的检查函数。 */
    public static ExecutionPermit permit(Connection connection, TenantAuditUpgradeCommand.IdentityMigrationProof proof) {
        if (connection == null || proof == null) throw invalid();
        proof.requireCurrent(connection);
        return new ExecutionPermit(connection, () -> proof.requireCurrent(connection), proof::previousTerminated);
    }

    /** 不暴露原账号、旧载荷、凭据或逐对象摘要。 */
    public static final class Plan {
        private final Map<Long,Entry> identities;
        private final byte[] sources;
        private final int proposed, unresolved;
        private Plan(Map<Long,Entry> identities,byte[] sources,int proposed,int unresolved) {
            this.identities=java.util.Collections.unmodifiableMap(new LinkedHashMap<>(identities));
            this.sources=sources.clone();this.proposed=proposed;this.unresolved=unresolved;
        }
        public int identityCount(){return identities.size();}
        public int proposedCount(){return proposed;}
        public int unresolvedCount(){return unresolved;}
        public String beforeFingerprint(){return fingerprint(this,false);}
        public String afterFingerprint(){return fingerprint(this,true);}
        public String beforeDigest(){return beforeFingerprint();}
        public String expectedAfterDigest(){return afterFingerprint();}
        public String currentDigest(){return beforeFingerprint();}
        public boolean matchesBefore(String expected){return beforeFingerprint().equals(expected);}
        public boolean matchesAfter(String expected){return afterFingerprint().equals(expected);}
        @JsonValue @Override public String toString(){return "全局身份迁移计划";}
    }
    public record Result(int updated,int unresolved,boolean alreadyApplied) { }

    public record CoverageTransition(String beforeSha256, String afterSha256) { }

    /** 固定原覆盖事实及应用已审定映射后应有的覆盖事实。 */
    public static CoverageTransition coverageTransition(Connection connection, Plan plan) {
        var before = GlobalLoginIdentityCoverage.read(connection, false);
        var after = expectedCoverage(before, plan.unresolvedCount(), plan.expectedAfterDigest());
        return new CoverageTransition(coverageFingerprint(before), coverageFingerprint(after));
    }

    public static String currentCoverageFingerprint(Connection connection) {
        return coverageFingerprint(GlobalLoginIdentityCoverage.read(connection, false));
    }

    private static String coverageFingerprint(GlobalLoginIdentityCoverage.State state) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            part(digest, "global-login-coverage-v1".getBytes(StandardCharsets.US_ASCII));
            part(digest, state.coverage().getBytes(StandardCharsets.US_ASCII));
            part(digest, ByteBuffer.allocate(Long.BYTES).putLong(state.generation()).array());
            nullablePart(digest, state.contract() == null ? null : state.contract().getBytes(StandardCharsets.US_ASCII));
            nullablePart(digest, state.digest() == null ? null : state.digest().getBytes(StandardCharsets.US_ASCII));
            return java.util.HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException failure) { throw invalid(); }
    }

    private static final class Entry {
        private final long id;
        private final byte[] username,phone,email;
        private final String version;
        private final List<byte[]> aliases=new ArrayList<>();
        private byte[] proposed;
        private boolean conflict;
        private Entry(long id,byte[] username,byte[] phone,byte[] email,String version) {
            this.id=id;this.username=copy(username);this.phone=copy(phone);this.email=copy(email);this.version=version;
        }
        private void addAlias(byte[] value){aliases.add(copy(value));}
        private boolean beforeEquals(Entry value) {
            return value!=null && id==value.id && Arrays.equals(username,value.username) && Arrays.equals(phone,value.phone)
                && Arrays.equals(email,value.email) && Objects.equals(version,value.version);
        }
        private boolean afterEquals(Entry value) {
            return value!=null && id==value.id && Arrays.equals(proposed,value.username)
                && Arrays.equals(phone,value.phone) && Arrays.equals(email,value.email)
                && LoginIdentityKeys.USERNAME_PHONE_VERSION.equals(value.version);
        }
        @Override public String toString(){return "原身份映射事实";}
    }

    /** 只读计划；实际应用前须由原入口复核完整来源和停写。 */
    public static Plan plan(Connection connection) {
        try {
            Objects.requireNonNull(connection);
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            Map<Long,Entry> entries=new LinkedHashMap<>();
            try(var statement=connection.prepareStatement("SELECT user_id,login_username,login_phone_key,login_email_key,"
                    + "login_normalization_version FROM platform_identity_user ORDER BY user_id");
                var rows=statement.executeQuery()) {
                while(rows.next()) {
                    long id=rows.getLong(1);if(rows.wasNull() || id<=0)throw invalid();
                    Entry entry=new Entry(id,rows.getBytes(2),rows.getBytes(3),rows.getBytes(4),rows.getString(5));
                    if(entries.putIfAbsent(id,entry)!=null)throw invalid();
                }
                clean(statement,rows);
            }
            readAliases(connection,entries,digest,"SELECT user_id,login_username,tenant_id FROM identity_tenant_member ORDER BY user_id,tenant_id");
            readAliases(connection,entries,digest,"SELECT user_id,username FROM platform_identity_profile ORDER BY user_id");
            boolean legacyExists=tableExists(connection,"fms_repository_state");
            part(digest,new byte[]{(byte)(legacyExists?1:0)});
            if(legacyExists)readLegacy(connection,entries,digest);
            Map<String, Set<Entry>> owners = new LinkedHashMap<>();
            try(var validation=jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            for(Entry entry:entries.values()) {
                if(entry.username==null && entry.version==null) {
                    if(entry.phone!=null || entry.email!=null)entry.conflict=true;
                    else try {entry.proposed=LoginIdentityKeys.requireUnambiguousLegacyUsername(entry.aliases);}
                    catch(RuntimeException unknown){entry.conflict=true;}
                } else if(entry.username==null || entry.version==null
                    || !(LoginIdentityKeys.CURRENT_VERSION.equals(entry.version)
                        || LoginIdentityKeys.USERNAME_PHONE_VERSION.equals(entry.version))) entry.conflict=true;
                else {
                    try {
                        String username=new String(entry.username,StandardCharsets.US_ASCII);
                        if(!Arrays.equals(entry.username,LoginIdentityKeys.username(username)))entry.conflict=true;
                        if(!entry.aliases.isEmpty()
                            && !Arrays.equals(entry.username,LoginIdentityKeys.requireUnambiguousLegacyUsername(entry.aliases))) {
                            entry.conflict=true;
                        }
                        if(entry.phone!=null && !Arrays.equals(entry.phone,LoginIdentityKeys.phone(
                                new String(entry.phone,StandardCharsets.US_ASCII))))entry.conflict=true;
                        if(entry.email!=null && (!LoginIdentityKeys.CURRENT_VERSION.equals(entry.version)
                                || !validEmailKey(entry.email,validation.getValidator())))entry.conflict=true;
                    } catch(RuntimeException invalid){entry.conflict=true;}
                }
                if (entry.username != null) addUsernameOwner(owners, entry.username, entry);
                // 未能确定本身份唯一用户名时，其原别名仍参与跨身份冲突核对。
                for (byte[] alias : entry.aliases) addUsernameOwner(owners, alias, entry);
            }
            }
            for (Set<Entry> matches : owners.values()) {
                if (matches.size() > 1) matches.forEach(entry -> entry.conflict = true);
            }
            int proposed=0,unresolved=0;
            for(Entry entry:entries.values()) {
                if(entry.conflict){entry.proposed=null;unresolved++;}
                else if(entry.proposed!=null)proposed++;
            }
            return new Plan(entries,digest.digest(),proposed,unresolved);
        } catch(Exception failure){throw invalid();}
    }

    private static void addUsernameOwner(Map<String, Set<Entry>> owners, byte[] username, Entry identity) {
        String key = Base64.getEncoder().encodeToString(username);
        owners.computeIfAbsent(key, ignored -> new HashSet<>()).add(identity);
    }

    private record EmailKeyInput(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Email String value) { }
    private static boolean validEmailKey(byte[] key,jakarta.validation.Validator validator) {
        try {
            String value=StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(key)).toString();
            return validator.validate(new EmailKeyInput(value)).isEmpty() && Arrays.equals(key,LoginIdentityKeys.email(value));
        } catch(java.nio.charset.CharacterCodingException | RuntimeException invalid) {return false;}
    }

    /** 由原安装入口持有有效proof、锁与独立事务后调用；不自行提交。 */
    public static Result apply(Connection connection,Plan original,ExecutionPermit permit) {
        if(original==null || permit==null)throw invalid();
        permit.require(connection);
        try {
            lockSources(connection);permit.require(connection);
            Plan current=plan(connection);
            if(!sameBefore(original,current))throw invalid();
            try(var update=connection.prepareStatement("UPDATE platform_identity_user SET login_username=?,login_normalization_version=?,update_time=update_time "
                    + "WHERE user_id=? AND login_username IS NULL AND login_normalization_version IS NULL "
                    + "AND login_phone_key IS NULL AND login_email_key IS NULL")) {
                permit.require(connection);
                for(Entry entry:original.identities.values())if(entry.proposed!=null) {
                    update.setBytes(1,entry.proposed);
                    update.setString(2,LoginIdentityKeys.USERNAME_PHONE_VERSION);update.setLong(3,entry.id);
                    if(update.executeUpdate()!=1 || update.getWarnings()!=null)throw invalid();
                }
            }
            permit.require(connection);
            Plan after=plan(connection);
            if (!sameAfter(original, after) || after.proposedCount() != 0
                || after.unresolvedCount() != original.unresolvedCount()) throw invalid();
            certifyCoverage(connection,after,permit);
            return new Result(original.proposed,original.unresolved,false);
        } catch(Exception failure) {
            permit.active=false;
            try{connection.rollback();}catch(java.sql.SQLException rollbackFailure){try{connection.close();}catch(java.sql.SQLException ignored){}}
            throw invalid();
        }
    }

    /** 原入口确认旧事务结束后才能续做；全匹配才认定已应用，混合或未知不重放。 */
    public static Result resume(Connection connection,Plan original,ExecutionPermit permit) {
        if (original == null) throw invalid();
        return resume(connection, original.beforeFingerprint(), original.afterFingerprint(), permit);
    }

    /** 跨进程只接受原入口保存的完整前后摘要；不接收或重建逐身份原文。 */
    public static Result resume(Connection connection,String beforeFingerprint,String afterFingerprint,ExecutionPermit permit) {
        if(permit==null || !validFingerprint(beforeFingerprint) || !validFingerprint(afterFingerprint))throw invalid();
        permit.require(connection);
        try {
            lockSources(connection);permit.require(connection);
            Plan current=plan(connection);
            if(!permit.previousTerminated())throw invalid();
            boolean matchesAfter = current.matchesBefore(afterFingerprint);
            if (!matchesAfter && (!current.matchesBefore(beforeFingerprint)
                || !current.matchesAfter(afterFingerprint))) throw invalid();
            var coverage = GlobalLoginIdentityCoverage.read(connection, true);
            if (matchesAfter) {
                if (completedCoverageMatches(current, afterFingerprint, coverage)) {
                    permit.require(connection);
                    return new Result(0, current.unresolvedCount(), true);
                }
                // 登录键实际推进后，覆盖锚必须随同一事务成立。
                if (!beforeFingerprint.equals(afterFingerprint)) throw invalid();
            } else if ("KNOWN".equals(coverage.coverage()) && afterFingerprint.equals(coverage.digest())) {
                throw invalid();
            }
            return apply(connection,current,permit);
        }catch(Exception failure){throw invalid();}
    }

    /** 完成迁移及读取原完成记录时，同时核对登录键和实际覆盖锚。 */
    public static void requireCompleted(Connection connection, String expectedAfterDigest, int unresolvedCount) {
        if (!validFingerprint(expectedAfterDigest) || unresolvedCount < 0) throw invalid();
        Plan current = plan(connection);
        if (!current.matchesBefore(expectedAfterDigest) || current.unresolvedCount() != unresolvedCount) throw invalid();
        var coverage = GlobalLoginIdentityCoverage.read(connection, false);
        if (!completedCoverageMatches(current, expectedAfterDigest, coverage)) throw invalid();
    }

    private static boolean completedCoverageMatches(Plan current, String expectedDigest,
            GlobalLoginIdentityCoverage.State coverage) {
        if (current.proposedCount() != 0) return false;
        if (current.unresolvedCount() > 0) return "UNKNOWN".equals(coverage.coverage());
        return "KNOWN".equals(coverage.coverage()) && expectedDigest.equals(coverage.digest());
    }

    /** 仅原固定入口的停写、备份和版本证明可将完整映射覆盖置为KNOWN。 */
    private static void certifyCoverage(Connection connection,Plan current,ExecutionPermit permit)throws java.sql.SQLException {
        permit.require(connection);
        var before=GlobalLoginIdentityCoverage.read(connection,true);
        if (current.proposedCount() != 0) throw invalid();
        var expected = expectedCoverage(before, current.unresolvedCount(), current.currentDigest());
        if (expected.equals(before)) return;
        try(var statement=connection.prepareStatement("UPDATE global_login_identity_coverage SET coverage_state='KNOWN',"
                + "generation=generation+1,writer_contract=?,source_batch_digest=? "
                + "WHERE id=1 AND BINARY coverage_state=BINARY ? AND generation=?")) {
            statement.setString(1,expected.contract());statement.setString(2,expected.digest());
            statement.setString(3,before.coverage());statement.setLong(4,before.generation());
            if(statement.executeUpdate()!=1 || statement.getWarnings()!=null)throw invalid();
        }
        if (!expected.equals(GlobalLoginIdentityCoverage.read(connection, false))) throw invalid();
        permit.require(connection);
    }

    private static GlobalLoginIdentityCoverage.State expectedCoverage(GlobalLoginIdentityCoverage.State before,
            int unresolved, String digest) {
        if (unresolved > 0) {
            if ("KNOWN".equals(before.coverage())) throw invalid();
            return before;
        }
        if ("KNOWN".equals(before.coverage()) && digest.equals(before.digest())) return before;
        if (before.generation() == Long.MAX_VALUE) throw invalid();
        return new GlobalLoginIdentityCoverage.State("KNOWN", before.generation() + 1,
            GlobalLoginIdentityCoverage.WRITER_CONTRACT, digest);
    }

    private static boolean validFingerprint(String value){return value!=null && value.matches("[A-F0-9]{64}");}
    private static String fingerprint(Plan plan,boolean after) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            part(digest,"global-login-identity-v1".getBytes(StandardCharsets.US_ASCII));part(digest,plan.sources);
            for(Entry entry:plan.identities.values()) {
                part(digest,ByteBuffer.allocate(8).putLong(entry.id).array());
                nullablePart(digest,after && entry.proposed!=null?entry.proposed:entry.username);
                nullablePart(digest,entry.phone);nullablePart(digest,entry.email);
                String version=after && entry.proposed!=null?LoginIdentityKeys.USERNAME_PHONE_VERSION:entry.version;
                if(version!=null && !StandardCharsets.UTF_8.newEncoder().canEncode(version))throw invalid();
                nullablePart(digest,version==null?null:version.getBytes(StandardCharsets.UTF_8));
            }
            return java.util.HexFormat.of().withUpperCase().formatHex(digest.digest());
        }catch(Exception failure){throw invalid();}
    }
    private static void nullablePart(MessageDigest digest,byte[] value) {
        digest.update((byte)(value==null?0:1));if(value!=null)part(digest,value);
    }

    private static boolean sameBefore(Plan a,Plan b) {
        if(!Arrays.equals(a.sources,b.sources) || !a.identities.keySet().equals(b.identities.keySet()))return false;
        return a.identities.values().stream().allMatch(entry->entry.beforeEquals(b.identities.get(entry.id)));
    }
    private static boolean sameAfter(Plan a,Plan b) {
        if(!Arrays.equals(a.sources,b.sources) || !a.identities.keySet().equals(b.identities.keySet()))return false;
        return a.identities.values().stream().allMatch(entry->entry.proposed==null
            ? entry.beforeEquals(b.identities.get(entry.id)) : entry.afterEquals(b.identities.get(entry.id)));
    }
    private static void lockSources(Connection connection)throws java.sql.SQLException {
        for(String sql:List.of("SELECT user_id FROM platform_identity_user ORDER BY user_id FOR UPDATE",
            "SELECT tenant_id,user_id FROM identity_tenant_member ORDER BY user_id,tenant_id FOR UPDATE",
            "SELECT user_id FROM platform_identity_profile ORDER BY user_id FOR UPDATE")) {
            try(var statement=connection.prepareStatement(sql);var rows=statement.executeQuery()) {
                while(rows.next()) { /* 仅固定行锁，不输出对象。 */ }
                clean(statement,rows);
            }
        }
        if(tableExists(connection,"fms_repository_state"))try(var statement=connection.prepareStatement(
                "SELECT state_key FROM fms_repository_state WHERE BINARY state_namespace=BINARY 'auth-user' ORDER BY state_key FOR UPDATE");
                var rows=statement.executeQuery()){while(rows.next()){}clean(statement,rows);}
    }
    private static void readAliases(Connection connection,Map<Long,Entry> entries,MessageDigest digest,String sql)
        throws java.sql.SQLException {
        part(digest,sql.getBytes(StandardCharsets.US_ASCII));
        try(var statement=connection.prepareStatement(sql);var rows=statement.executeQuery()) {
            while(rows.next()) {
                long id=rows.getLong(1);if(rows.wasNull() || id<=0)throw invalid();
                byte[] alias=rows.getBytes(2);Entry entry=entries.get(id);
                if(entry==null || alias==null)throw invalid();
                entry.addAlias(alias);part(digest,ByteBuffer.allocate(8).putLong(id).array());part(digest,alias);
                if(rows.getMetaData().getColumnCount()==3) {
                    long tenantId=rows.getLong(3);if(rows.wasNull() || tenantId<=0)throw invalid();
                    part(digest,ByteBuffer.allocate(8).putLong(tenantId).array());
                }
            }
            clean(statement,rows);
        }
    }
    private static void readLegacy(Connection connection,Map<Long,Entry> entries,MessageDigest digest)throws Exception {
        part(digest,"auth-user".getBytes(StandardCharsets.US_ASCII));
        // 旧载荷可能含口令散列；只让数据库投影身份字段，绝不读取或摘要整份JSON。
        // 对可能隐藏重复键的Unicode转义及任意重复键名保守拒绝，不能由数据库折叠后猜测身份。
        String projection="SELECT state_key,JSON_TYPE(JSON_EXTRACT(payload_json,'$.userId')),"
            + "JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.userId')),"
            + "JSON_TYPE(JSON_EXTRACT(payload_json,'$.username')),"
            + "CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.username')) AS BINARY),"
            + "CASE WHEN JSON_VALID(payload_json)=1 AND LOCATE(CONCAT(CHAR(92),'u'),payload_json)=0 "
            + "AND REGEXP_INSTR(payload_json,'\"userId\"[[:space:]]*:',1,1)>0 "
            + "AND REGEXP_INSTR(payload_json,'\"userId\"[[:space:]]*:',1,2)=0 "
            + "AND REGEXP_INSTR(payload_json,'\"username\"[[:space:]]*:',1,1)>0 "
            + "AND REGEXP_INSTR(payload_json,'\"username\"[[:space:]]*:',1,2)=0 THEN 1 ELSE 0 END "
            + "FROM fms_repository_state ";
        try(var statement=connection.prepareStatement(projection
                + "WHERE BINARY state_namespace=BINARY 'auth-user' ORDER BY state_key");var rows=statement.executeQuery()) {
            while(rows.next()) {
                String key=rows.getString(1),idType=rows.getString(2),jsonId=rows.getString(3),usernameType=rows.getString(4);
                byte[] username=rows.getBytes(5);int unambiguous=rows.getInt(6);
                if(rows.wasNull() || unambiguous!=1 || key==null || !key.matches("[1-9][0-9]*")
                    || !"INTEGER".equals(idType) || !key.equals(jsonId) || !"STRING".equals(usernameType)
                    || username==null)throw invalid();
                long id=Long.parseLong(key);if(!Long.toString(id).equals(key))throw invalid();
                Entry entry=entries.get(id);if(entry==null)throw invalid();
                entry.addAlias(username);part(digest,key.getBytes(StandardCharsets.US_ASCII));part(digest,username);
            }
            clean(statement,rows);
        }
    }
    private static boolean tableExists(Connection connection,String table)throws java.sql.SQLException {
        try(var statement=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ?")) {
            statement.setString(1,table);
            try(var rows=statement.executeQuery()) {
                if(!rows.next())throw invalid();long count=rows.getLong(1);
                if(rows.wasNull() || count<0 || count>1 || rows.next())throw invalid();clean(statement,rows);return count==1;
            }
        }
    }
    private static void part(MessageDigest digest,byte[] value){digest.update(ByteBuffer.allocate(4).putInt(value.length).array());digest.update(value);}
    private static void clean(java.sql.PreparedStatement statement,java.sql.ResultSet rows)throws java.sql.SQLException {
        if(statement.getWarnings()!=null || rows.getWarnings()!=null)throw invalid();
    }
    private static byte[] copy(byte[] value){return value==null?null:value.clone();}
    private static IllegalStateException invalid(){return new IllegalStateException("全局身份映射事实不可核");}
}
