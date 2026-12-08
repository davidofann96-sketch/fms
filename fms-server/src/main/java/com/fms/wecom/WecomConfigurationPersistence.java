package com.fms.wecom;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 企微具名Mapper的结果／写入警告护栏，不授予来源、操作或运行权限。 */
@Configuration(proxyBeanMethods=false)
public class WecomConfigurationPersistence {
    @Bean
    public WecomCurrentApplicationWarnings wecomConfigurationWarnings() {
        return new WecomCurrentApplicationWarnings();
    }
}
