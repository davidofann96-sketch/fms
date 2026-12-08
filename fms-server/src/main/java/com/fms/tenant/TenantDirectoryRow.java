package com.fms.tenant;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import java.util.Locale;
import lombok.Getter;
import lombok.Setter;

/** 公共目录与生命周期身份关联的一次查询结果；不能替代鉴权。 */
@Getter
@Setter
@TableName("tenant")
public class TenantDirectoryRow {
    @TableId(type = IdType.INPUT)
    private Long id;
    private String tenantCode;
    private String tenantName;
    private String shortName;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    @TableField(exist = false) private Long fenceId;
    @TableField(exist = false) private String fenceCode;
    @TableField(exist = false) private String fenceKey;
    @TableField(exist = false) private String fenceStatus;
    @TableField(exist = false) private Long registryId;
    @TableField(exist = false) private String registryCode;
    @TableField(exist = false) private LocalDateTime retiredAt;
    @TableField(exist = false) private Integer activeIdentityCount;

    public String getTenantConfigTable() {
        requireConsistent();
        return tenantCode.toLowerCase(Locale.ROOT) + "_tenant_config";
    }

    public void requireConsistent() {
        new TenantDirectoryIdentity(id, tenantCode, status, fenceId, fenceCode, fenceKey,
            fenceStatus, registryId, registryCode, retiredAt, activeIdentityCount).requireConsistent();
    }
}
