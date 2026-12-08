package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import org.springframework.http.HttpStatus;

/** 仅三个配置入口的已核分类；类别不代替实际写入、完成或回滚证明。 */
@JsonIgnoreType
public final class WecomConfigurationFailure extends IllegalStateException {
    private final Kind kind;
    private WecomConfigurationFailure(Kind kind) {super(kind.message);this.kind=kind;}
    static WecomConfigurationFailure conflict() {return new WecomConfigurationFailure(Kind.CONFLICT);}
    public static WecomConfigurationFailure unavailable() {return new WecomConfigurationFailure(Kind.UNAVAILABLE);}
    static WecomConfigurationFailure unknown() {return new WecomConfigurationFailure(Kind.UNKNOWN);}
    int code() {return kind.code;}
    HttpStatus status() {return kind.status;}
    private enum Kind {
        CONFLICT(1093,HttpStatus.CONFLICT,"配置或验证依据已变化，请重新读取后操作"),
        UNAVAILABLE(1094,HttpStatus.SERVICE_UNAVAILABLE,"配置验证或可信资源暂不可核"),
        UNKNOWN(1095,HttpStatus.SERVICE_UNAVAILABLE,"配置保存结果待核实，请勿自动重试");
        final int code;final HttpStatus status;final String message;
        Kind(int code,HttpStatus status,String message) {this.code=code;this.status=status;this.message=message;}
    }
}
