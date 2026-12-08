package com.fms.wecom;

import com.fms.auth.AuthLoginResponse;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.validation.Valid;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class WecomLoginController {
    private final WecomLoginFlow flow;
    private final org.springframework.beans.factory.ObjectProvider<WecomLoginFlow> availableFlow;
    public WecomLoginController(WecomLoginFlow flow){this.flow=Objects.requireNonNull(flow);this.availableFlow=null;}
    @org.springframework.beans.factory.annotation.Autowired
    public WecomLoginController(org.springframework.beans.factory.ObjectProvider<WecomLoginFlow> availableFlow) {
        this.flow=null;this.availableFlow=Objects.requireNonNull(availableFlow);
    }

    @PostMapping("/api/v1/wecom/login")
    public ResponseEntity<ApiResponse<AuthLoginResponse>> login(@Valid @RequestBody WecomLoginRequest request,jakarta.servlet.http.HttpServletRequest browser) {
        var current=flow!=null?flow:availableFlow.getIfAvailable();
        if(current==null)return ResponseEntity.internalServerError().cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(9001,"企业微信登录暂不可用，请稍后重新发起",requestId()));
        WecomLoginBrowserBinding.require(request.state(),browser.getCookies());
        try {
            var result=current.login(request);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(org.springframework.http.HttpHeaders.SET_COOKIE,WecomLoginBrowserBinding.clear())
                .body(ApiResponse.success(result,requestId()));
        } catch(RuntimeException failure) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .header(org.springframework.http.HttpHeaders.SET_COOKIE,WecomLoginBrowserBinding.clear())
                .body(ApiResponse.failure(4002,"本次扫码登录不可用，请重新发起",requestId()));
        }
    }

    @ExceptionHandler({RuntimeException.class,org.springframework.web.bind.MethodArgumentNotValidException.class})
    public ResponseEntity<ApiResponse<Void>> error(Exception failure) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(4002,"本次扫码登录不可用，请重新发起",requestId()));
    }

    private String requestId(){return RequestContextHolder.get()==null?"":RequestContextHolder.get().requestId();}
}
