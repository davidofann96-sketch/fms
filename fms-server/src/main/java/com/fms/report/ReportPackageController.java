package com.fms.report;

import com.fms.security.PermissionService;
import org.springframework.web.bind.annotation.RestController;

/** 报告包工作台入口的类型声明；路由和业务行为尚未实现。 */
@RestController
public class ReportPackageController {
    private final PermissionService permissionService;

    public ReportPackageController(PermissionService permissionService) {
        this.permissionService = permissionService;
    }
}
