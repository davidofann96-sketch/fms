package com.fms.wecom;

import com.fms.wecom.JdbcWecomCurrentApplications.RegisteredEntry;
import com.fms.wecom.WecomConfigurationCommands.Application;
import com.fms.wecom.WecomConfigurationCommands.Scope;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 消费与登录入口相同的装配期可信快照；不从配置表单建立登记，不批准或执行外部协议调用。 */
final class WecomConfigurationRegistrations implements WecomConfigurationCommands.Registrations {
    private final Map<Owner,List<Application>> applications;
    private final Map<String,String> callbacks;
    private final Map<String,RegisteredEntry> registeredEntries;

    WecomConfigurationRegistrations(List<RegisteredEntry> entries,Map<String,String> callbackUris) {
        var values=new HashMap<Owner,Set<Application>>();var entryKeys=new HashMap<String,RegisteredEntry>();
        var codes=new HashMap<Long,String>();var identities=new HashMap<String,Long>();
        for(var entry:List.copyOf(entries)) {
            require(entry!=null && entryKeys.putIfAbsent(entry.entryReference(),entry)==null);
            String previous=codes.putIfAbsent(entry.tenantId(),entry.tenantCode());
            require(previous==null || previous.equals(entry.tenantCode()));
            Long id=identities.putIfAbsent(entry.tenantCode().toUpperCase(Locale.ROOT),entry.tenantId());
            require(id==null || id.longValue()==entry.tenantId());
            var owner=new Owner(Long.toString(entry.tenantId()),entry.tenantCode());
            var app=new Application(entry.applicationReference(),entry.callbackReference());
            values.computeIfAbsent(owner,key -> new HashSet<>()).add(app);
        }
        var uris=new HashMap<String,String>();
        for(var entry:Map.copyOf(callbackUris).entrySet()) {
            text(entry.getKey());text(entry.getValue());URI uri;
            try{uri=URI.create(entry.getValue());}catch(IllegalArgumentException invalid){throw unavailable();}
            require(("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost()!=null && uri.getRawUserInfo()==null && uri.getRawFragment()==null);
            uris.put(entry.getKey(),entry.getValue());
        }
        var registered=new HashMap<Owner,List<Application>>();values.forEach((owner,apps) -> registered.put(owner,List.copyOf(apps)));
        applications=Map.copyOf(registered);callbacks=Map.copyOf(uris);registeredEntries=Map.copyOf(entryKeys);
    }

    @Override public Application requireCurrent(Scope scope,WecomConfigurationValues input) {
        require(scope!=null && input!=null);var registered=applications.get(new Owner(scope.tenantId(),scope.tenantCode()));require(registered!=null);
        if(input.redirectUri()==null)require(registered.size()==1);
        var matching=registered.stream().filter(app -> callbacks.containsKey(app.callbackReference())
            && (input.redirectUri()==null || input.redirectUri().equals(callbacks.get(app.callbackReference())))).toList();
        require(matching.size()==1);return matching.getFirst();
    }

    String callbackFor(RegisteredEntry entry) {
        require(entry!=null && entry.equals(registeredEntries.get(entry.entryReference())));
        String uri=callbacks.get(entry.callbackReference());require(uri!=null);return uri;
    }

    String entryForTenant(String tenantCode) {
        com.fms.tenant.TenantCodeValidator.requireValid(tenantCode);
        var matching=registeredEntries.values().stream().filter(e -> e.tenantCode().equalsIgnoreCase(tenantCode)).toList();
        require(matching.size()==1);return matching.getFirst().entryReference();
    }

    private record Owner(String id,String code) {}
    private static void text(String value){require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));}
    private static void require(boolean valid){if(!valid)throw unavailable();}
    private static WecomConfigurationFailure unavailable(){return WecomConfigurationFailure.unavailable();}
}
