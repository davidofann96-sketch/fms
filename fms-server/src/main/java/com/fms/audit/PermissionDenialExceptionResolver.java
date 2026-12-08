package com.fms.audit;

import com.fms.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/** 在业务代理及原事务退出后追加已有安全拒绝，再沿原控制器的异常响应合同返回。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
final class PermissionDenialExceptionResolver implements HandlerExceptionResolver {
    private final HandlerExceptionResolver mvc;

    PermissionDenialExceptionResolver(@Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver mvc) {
        this.mvc = mvc;
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
        Object handler, Exception exception) {
        if (!(exception instanceof AuditService.PendingPermissionDenial denial)) return null;
        BusinessException result;
        try {
            denial.complete();
            result = new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        } catch (RuntimeException unavailable) {
            result = AuditService.denialAuditUnavailable();
        }
        return mvc.resolveException(request, response, handler, result);
    }
}
