package com.fms.wecom;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 配置请求专用标量合同；不允许Jackson替输入修类型，也不接受客户端目标或测试证明。 */
public final class WecomConfigRequestDeserializer extends JsonDeserializer<WecomConfigRequest> {
    private static final Set<String> FIELDS=Set.of("corpId","agentId","appSecret","redirectUri","enabled","autoSync","firstScanMode",
        "verifyMode","enterpriseVerifyCode","jwtExpiresHours","refreshExpiresDays","idleTimeoutHours","expectedConfigRevision","secretAction","verificationSecretAction");

    @Override public WecomConfigRequest deserialize(JsonParser parser,DeserializationContext context) throws IOException {
        Map<String,Object> values=new HashMap<>();Set<String> seen=new HashSet<>();
        try {
            require(parser.currentToken()==JsonToken.START_OBJECT);
            while(parser.nextToken()!=JsonToken.END_OBJECT) {
                require(parser.currentToken()==JsonToken.FIELD_NAME);
                String name=parser.currentName();require(FIELDS.contains(name) && seen.add(name));
                JsonToken token=parser.nextToken();require(token!=null);
                values.put(name,value(parser,name,token));
            }
            require(parser.nextToken()==null);
            var request=new WecomConfigRequest((String)values.get("corpId"),(String)values.get("agentId"),(String)values.get("appSecret"),
                (String)values.get("redirectUri"),(Boolean)values.get("enabled"),(Boolean)values.get("autoSync"),
                enumeration(values,"firstScanMode",WecomFirstScanMode.class),enumeration(values,"verifyMode",WecomVerifyMode.class),
                (String)values.get("enterpriseVerifyCode"),(Integer)values.get("jwtExpiresHours"),(Integer)values.get("refreshExpiresDays"),
                (Integer)values.get("idleTimeoutHours"),(String)values.get("expectedConfigRevision"),
                enumeration(values,"secretAction",WecomConfigRequest.SecretAction.class),enumeration(values,"verificationSecretAction",WecomConfigRequest.SecretAction.class));
            WecomConfigurationInput.freeze(request);
            return request;
        } catch(IOException | RuntimeException invalid) { throw JsonMappingException.from(parser,"企微配置请求参数不合法"); }
        finally {values.clear();}
    }

    private static Object value(JsonParser parser,String name,JsonToken token) throws IOException {
        if(token==JsonToken.VALUE_NULL)return null;
        return switch(name) {
            case "enabled","autoSync" -> {require(token==JsonToken.VALUE_TRUE || token==JsonToken.VALUE_FALSE);yield token==JsonToken.VALUE_TRUE;}
            case "jwtExpiresHours","refreshExpiresDays","idleTimeoutHours" -> {require(token==JsonToken.VALUE_NUMBER_INT);yield parser.getIntValue();}
            default -> {require(token==JsonToken.VALUE_STRING);yield parser.getText();}
        };
    }
    private static <T extends Enum<T>> T enumeration(Map<String,Object> values,String name,Class<T> type) {
        String value=(String)values.get(name);return value==null?null:Enum.valueOf(type,value);
    }
    private static void require(boolean valid) {if(!valid)throw new IllegalArgumentException("企微配置请求参数不合法");}
}
