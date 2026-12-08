package com.fms;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 调度与真实服务分开注册，关闭调度不替换业务实现。 */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="fms.scheduling.enabled", havingValue="true", matchIfMissing=true)
@EnableScheduling
public class RuntimeSchedulingConfiguration {
}
