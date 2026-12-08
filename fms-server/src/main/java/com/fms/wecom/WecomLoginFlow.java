package com.fms.wecom;

import com.fms.auth.AuthLoginResponse;
import com.fms.auth.AuthService;
import com.fms.auth.PrimaryTransactionContexts;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import javax.sql.DataSource;

/** 扫码材料只经原尝试与供应商协议取得身份；提交成功后才交付原认证响应。 */
final class WecomLoginFlow {
    private final WecomLoginAttempts attempts;
    private final WecomLoginIdentityProtocol protocol;
    private final WecomConfigurationRegistrations registrations;
    private final WecomLoginEmployeeReader employees;
    private final AuthService authentication;
    private final PrimaryTransactionContexts transactions;
    private final DataSource source;
    private final String callbackReference;
    private WecomManualReview manualReview;
    private WecomRecoveryProofs recoveryProofs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setManualReview(WecomManualReview review) { this.manualReview = Objects.requireNonNull(review); }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRecoveryProofs(WecomRecoveryProofs proofs) { this.recoveryProofs = Objects.requireNonNull(proofs); }

    WecomLoginFlow(WecomLoginAttempts attempts,WecomLoginIdentityProtocol protocol,
            WecomConfigurationRegistrations registrations,WecomLoginEmployeeReader employees,
            AuthService authentication,PrimaryTransactionContexts transactions,DataSource source,String callbackReference) {
        this.attempts=Objects.requireNonNull(attempts);this.protocol=Objects.requireNonNull(protocol);
        this.registrations=Objects.requireNonNull(registrations);this.employees=Objects.requireNonNull(employees);
        this.authentication=Objects.requireNonNull(authentication);this.transactions=Objects.requireNonNull(transactions);
        this.source=Objects.requireNonNull(source);
        if(callbackReference==null || callbackReference.isBlank())throw unavailable();
        this.callbackReference=callbackReference;
    }

    AuthLoginResponse login(WecomLoginRequest request) {
        if(request==null || request.state()==null || request.code()==null || request.code().isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(request.code())
            || request.code().getBytes(StandardCharsets.UTF_8).length>512)throw unavailable();
        var claim=attempts.claimForExchange(request.state(),callbackReference,registrations);
        var response=protocol.exchange(claim,request.code());
        Object result = attempts.completeIdentity(claim,response,(connection,context,identity)->{
            identity.consume(source,connection,context);
            var employee=employees.lockCurrent(identity,connection,context).orElseThrow(WecomLoginFlow::unavailable);
            if (employee.userId() == null) {
                if (manualReview == null || request.verificationCode() == null || request.verificationCode().isBlank()
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(request.verificationCode())) throw unavailable();
                return manualReview.reserve(claim, response, identity, employee, connection, context);
            }
            return authentication.issueWecomSession(identity,employee,transactions,connection,context);
        });
        if (result instanceof AuthLoginResponse authenticated) return authenticated;
        if (!(result instanceof WecomManualReview.Reservation reservation) || manualReview == null) throw unavailable();
        var verified = manualReview.verify(reservation, request.verificationCode());
        boolean pending = attempts.completeFirstVerification(claim, response, reservation,
            (connection, context, identity) -> manualReview.finish(reservation, verified, identity, connection, context));
        if (!pending) throw unavailable();
        return new AuthLoginResponse(null, null, 0, false, null, java.util.List.of(), java.util.List.of(),
            "PENDING_REVIEW", null);
    }

    WecomLoginAttempts.RecoveryAuthorization startRecovery(String recoveryRequestId, String entryReference) {
        return attempts.issueRecoveryAuthorization(entryReference, registrations, recoveryRequestId, authentication, callbackReference);
    }

    WecomRecoveryProofs.Verified verifyRecovery(String state, String code) {
        if (recoveryProofs == null) throw WecomRecoveryProofs.unavailable();
        var claim = attempts.claimRecovery(state, callbackReference, registrations, authentication);
        var response = protocol.exchange(claim, code);
        return attempts.completeRecoveryIdentity(claim, response, authentication, (connection, context, identity) -> {
            identity.consume(source, connection, context);
            var employee = employees.lockCurrent(identity, connection, context).orElseThrow(WecomRecoveryProofs::rejected);
            String version = authentication.checkWecomRecoveryIdentity(identity, employee, identity.recovery(), connection, context);
            return recoveryProofs.issue(identity, employee, version, connection, context);
        });
    }

    private static IllegalStateException unavailable(){return new IllegalStateException("本次扫码登录不可用，请重新发起");}
}
