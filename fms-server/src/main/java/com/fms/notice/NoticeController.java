package com.fms.notice;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 用户仅可管理本人站内通知；通知生成由各业务事件在服务内调用。 */
@RestController
@RequestMapping({"/api/v1/notifications", "/api/v1/notices"})
public class NoticeController {
    private final NoticeService noticeService;
    private final PermissionService permissionService;
    private final com.fms.wecom.WecomNoticeBindingService wecomBindings;

    public NoticeController(NoticeService noticeService, PermissionService permissionService) {
        this(noticeService,permissionService,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public NoticeController(NoticeService noticeService, PermissionService permissionService,
            com.fms.wecom.WecomNoticeBindingService wecomBindings) {
        this.noticeService = noticeService;
        this.permissionService = permissionService;
        this.wecomBindings = wecomBindings;
    }

    @GetMapping
    public ApiResponse<List<NoticeResponse>> list(
        @RequestParam(defaultValue = "false") boolean unreadOnly,
        @RequestParam(required = false) NoticeType type
    ) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(
            noticeService.listForUser(principal.tenantCode(), principal.userId(), unreadOnly, type)
                .stream().map(NoticeResponse::from).toList(), requestId()
        );
    }

    @GetMapping("/page")
    public ApiResponse<NoticePageResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "false") boolean unreadOnly,
        @RequestParam(required = false) Boolean read,
        @RequestParam(required = false) NoticeType type,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate
    ) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(NoticePageResponse.from(noticeService.pageForUser(
            principal.tenantCode(), principal.userId(), page, unreadOnly, read, type, fromDate, toDate
        )), requestId());
    }

    @GetMapping("/{noticeId}")
    public ResponseEntity<ApiResponse<NoticeDetail>> detail(@PathVariable String noticeId) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        var detail = noticeService.detail(principal.tenantCode(), principal.userId(), parseId(noticeId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(detail, requestId()));
    }

    @GetMapping("/unread-summary")
    public ApiResponse<NoticeDetail.UnreadSummary> unreadSummary() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(NoticeDetail.UnreadSummary.from(
            noticeService.listForUser(principal.tenantCode(), principal.userId(), true)), requestId());
    }

    @GetMapping("/unread-count")
    public ApiResponse<Long> unreadCount() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(noticeService.unreadCount(principal.tenantCode(), principal.userId()), requestId());
    }

    @GetMapping("/preferences")
    public ApiResponse<List<NoticePreference>> listPreferences() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(noticeService.listPreferences(principal.tenantCode(), principal.userId()), requestId());
    }

    @GetMapping("/preferences/channels")
    public ApiResponse<NoticeChannelPreference> channelPreference() {
        JwtUserPrincipal principal=permissionService.currentPrincipal();
        return ApiResponse.success(noticeService.channelPreference(principal.tenantCode(),principal.userId()),requestId());
    }

    @GetMapping("/preferences/channel-availability")
    public ApiResponse<com.fms.wecom.WecomNoticeBindingService.OwnChannelAvailability> channelAvailability() {
        permissionService.currentPrincipal();
        var availability=wecomBindings==null?com.fms.wecom.WecomNoticeBindingService.OwnChannelAvailability.UNKNOWN
            :wecomBindings.currentOwnChannelAvailability();
        return ApiResponse.success(availability,requestId());
    }

    @PutMapping("/preferences/channels")
    public ApiResponse<NoticeChannelPreference> setChannelPreference(@RequestBody com.fasterxml.jackson.databind.JsonNode request) {
        if(request==null || !request.isObject() || request.size()!=2 || !request.has("inAppEnabled")
                || !request.get("inAppEnabled").isBoolean() || !request.has("wecomEnabled") || !request.get("wecomEnabled").isBoolean())
            throw invalidPreference();
        JwtUserPrincipal principal=permissionService.currentPrincipal();
        return ApiResponse.success(noticeService.setChannelPreference(principal.tenantCode(),principal.userId(),
            request.get("inAppEnabled").booleanValue(),request.get("wecomEnabled").booleanValue()),requestId());
    }
    @PutMapping("/preferences/{type}")
    public ApiResponse<NoticePreference> updatePreference(
        @PathVariable NoticeType type, @RequestBody NoticePreferenceUpdateRequest request
    ) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (request == null) throw invalidPreference();
        return ApiResponse.success(
            noticeService.setPreference(
                principal.tenantCode(), principal.userId(), type, request.inAppEnabled(), request.wecomEnabled()
            ),
            requestId()
        );
    }

    @PutMapping("/{noticeId}/read")
    public ApiResponse<NoticeResponse> markRead(@PathVariable String noticeId) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(NoticeResponse.from(noticeService.markRead(
            principal.tenantCode(), principal.userId(), parseId(noticeId)
        )), requestId());
    }

    @org.springframework.web.bind.annotation.PutMapping("/read-all")
    public ApiResponse<Void> markAllRead() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        noticeService.markAllRead(principal.tenantCode(), principal.userId());
        return ApiResponse.success(null, requestId());
    }

    @DeleteMapping("/{noticeId}")
    public ApiResponse<DeleteResult> delete(@PathVariable String noticeId) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        noticeService.delete(principal.tenantCode(), principal.userId(), parseId(noticeId));
        return ApiResponse.success(new DeleteResult(noticeId, true), requestId());
    }

    public record DeleteResult(String noticeId, boolean deleted) { }
    public record BatchDeleteResult(String uniqueCount, String deletedCount) { }

    @PostMapping("/batch-delete")
    public ApiResponse<BatchDeleteResult> batchDelete(@RequestBody com.fasterxml.jackson.databind.JsonNode body) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (body == null || !body.isObject() || body.size() != 1 || !body.path("noticeIds").isArray()
                || body.get("noticeIds").isEmpty()) throw invalidNotice();
        var ids = new java.util.TreeSet<Long>();
        for (var item : body.get("noticeIds")) {
            if (!item.isTextual()) throw invalidNotice();
            ids.add(parseId(item.textValue()));
        }
        int count = noticeService.deleteBatch(principal.tenantCode(), principal.userId(), List.copyOf(ids));
        return ApiResponse.success(new BatchDeleteResult(Integer.toString(ids.size()), Integer.toString(count)), requestId());
    }

    private static long parseId(String value) {
        try { return NoticeIdDeserializer.parse(value); }
        catch (IllegalArgumentException invalid) { throw invalidNotice(); }
    }

    private static com.fms.common.exception.BusinessException invalidNotice() {
        return new com.fms.common.exception.BusinessException(6001, "通知参数无效", org.springframework.http.HttpStatus.BAD_REQUEST);
    }

    @DeleteMapping("/batch")
    public ApiResponse<Integer> deleteBatch(@Valid @RequestBody NoticeBatchDeleteRequest request) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return ApiResponse.success(
            noticeService.deleteBatch(principal.tenantCode(), principal.userId(), request.noticeIds()), requestId()
        );
    }

    private static com.fms.common.exception.BusinessException invalidPreference() {
        return new com.fms.common.exception.BusinessException(4002, "请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> invalidRequestBody(jakarta.servlet.http.HttpServletRequest request) {
        if (request.getRequestURI().endsWith("/batch-delete")) {
            return ResponseEntity.badRequest().body(ApiResponse.failure(6001, "通知参数无效", requestId()));
        }
        return invalidRequestBody();
    }

    public ResponseEntity<ApiResponse<Void>> invalidRequestBody() {
        return ResponseEntity.badRequest().body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
