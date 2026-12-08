package com.fms.external;

@FunctionalInterface
interface ExternalCommandFaultInjector {
    ExternalCommandFaultInjector NONE = point -> { };

    void hit(ExternalCommandFaultPoint point);
}
