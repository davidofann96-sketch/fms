package com.fms.wecom;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 只将已提交的本次授权链接交付一次；生产依赖仍须完整装配。 */
@RestController
@RequestMapping("/api/v1/wecom/auth-url")
public final class WecomAuthorizationController {
    private final WecomAuthorizationUrls urls;
    private final org.springframework.beans.factory.ObjectProvider<WecomAuthorizationUrls> availableUrls;

    public WecomAuthorizationController(WecomAuthorizationUrls urls) {
        this.urls = Objects.requireNonNull(urls);
        this.availableUrls=null;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WecomAuthorizationController(org.springframework.beans.factory.ObjectProvider<WecomAuthorizationUrls> availableUrls) {
        this.urls=null;this.availableUrls=Objects.requireNonNull(availableUrls);
    }

    @GetMapping
    public ResponseEntity<ApiResponse<WecomAuthUrlResponse>> authUrl(@RequestParam("tenantCode") String tenantCode) {
        var current=urls!=null?urls:availableUrls.getIfAvailable();
        if(current==null)throw new IllegalStateException("授权入口暂不可用");
        var authorization=current.forTenant(tenantCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(org.springframework.http.HttpHeaders.SET_COOKIE,WecomLoginBrowserBinding.issue(authorization))
            .body(ApiResponse.success(authorization, requestId()));
    }

    // Spring默认让HEAD调用GET；本入口不能为无交付的HEAD创建一次性尝试。
    @RequestMapping(method = RequestMethod.HEAD)
    public ResponseEntity<ApiResponse<Void>> head() {
        return ResponseEntity.status(405).allow(HttpMethod.GET).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(4050, "请求方法不支持", requestId()));
    }

    @ExceptionHandler({RuntimeException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> error(Exception exception) {
        if (exception instanceof MissingServletRequestParameterException) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
        }
        return ResponseEntity.internalServerError().cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(9001, "本次扫码尝试不可用，请重新发起", requestId()));
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
