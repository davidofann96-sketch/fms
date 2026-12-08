package com.fms.asset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/** 同一设备组合的一次人工实测。标距取当前模板和纸张生成的样张。 */
record AssetLabelCalibration(Configuration configuration, BigDecimal scaleX, BigDecimal scaleY,
    BigDecimal offsetXmm, BigDecimal offsetYmm, BigDecimal measuredWidthMm, BigDecimal measuredHeightMm,
    BigDecimal measuredOffsetXmm, BigDecimal measuredOffsetYmm, Long expectedCalibrationRevision) {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> FIELDS = Set.of("tenantCode", "operationId", "device", "driver", "paper",
        "configurationId", "scaleX", "scaleY", "offsetXmm", "offsetYmm", "measuredWidthMm", "measuredHeightMm",
        "measuredOffsetXmm", "measuredOffsetYmm", "expectedCalibrationRevision");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");

    static AssetLabelCalibration parse(JsonNode raw) {
        if (raw == null || !raw.isObject()) throw invalid("校准须提交设备组合、调整值及实际量测");
        raw.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field)) throw invalid("校准请求包含未知字段");
        });
        var previous = raw.get("expectedCalibrationRevision");
        Long revision = previous == null || previous.isNull() ? null : AssetLabelTemplateService.positive(previous.textValue());
        return new AssetLabelCalibration(Configuration.parse(raw),
            decimal(raw, "scaleX", true), decimal(raw, "scaleY", true),
            decimal(raw, "offsetXmm", false), decimal(raw, "offsetYmm", false),
            decimal(raw, "measuredWidthMm", true), decimal(raw, "measuredHeightMm", true),
            decimal(raw, "measuredOffsetXmm", false), decimal(raw, "measuredOffsetYmm", false), revision);
    }

    BigDecimal scaleXFactor() { return scaleX.movePointLeft(2); }
    BigDecimal scaleYFactor() { return scaleY.movePointLeft(2); }

    ObjectNode content() {
        // 归档只保存产生输出的配置和实测，操作号与提交前序由原请求收据独立绑定。
        return configuration.json().put("scaleX", scaleX.toPlainString()).put("scaleY", scaleY.toPlainString())
            .put("offsetXmm", offsetXmm.toPlainString()).put("offsetYmm", offsetYmm.toPlainString())
            .put("measuredWidthMm", measuredWidthMm.toPlainString()).put("measuredHeightMm", measuredHeightMm.toPlainString())
            .put("measuredOffsetXmm", measuredOffsetXmm.toPlainString()).put("measuredOffsetYmm", measuredOffsetYmm.toPlainString());
    }

    static AssetLabelCalibration stored(String content) {
        if (content == null) throw unavailable();
        try {
            var node = JSON.readTree(content);
            var calibration = parse(node);
            if (!calibration.content().equals(node)) throw unavailable();
            return calibration;
        } catch (JsonProcessingException | BusinessException invalid) {
            throw unavailable();
        }
    }

    private static BigDecimal decimal(JsonNode raw, String key, boolean positive) {
        var field = raw.path(key);
        BigDecimal value;
        if (field.isNumber() && Double.isFinite(field.doubleValue())) {
            value = field.decimalValue();
        } else if (field.isTextual() && field.textValue().length() <= 128 && DECIMAL.matcher(field.textValue()).matches()) {
            value = new BigDecimal(field.textValue());
        } else {
            throw invalid("比例、偏移及实测值须显式填写十进制数值");
        }
        value = value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
        // 先限制展开后的表示长度，避免科学计数法触发巨大的毫米字符串。
        if (value.precision() > 128 || Math.abs((long) value.scale()) > 128
            || (long) value.precision() - value.scale() > 128) throw invalid("校准数值精度超限");
        if (positive && value.signum() <= 0) throw invalid("横纵比例和实测标距均须为正数");
        return value;
    }

    /** 用索引摘要定位后仍按四个原值逐项比对，设备或驱动的同名近似不能沿用校准。 */
    record Configuration(String device, String driver, String paper, String configurationId) {
        static Configuration parse(JsonNode raw) {
            if (raw == null || !raw.isObject()) throw invalid("缺少校准设备组合");
            String device = identifier(raw, "device");
            String driver = identifier(raw, "driver");
            String paper = raw.path("paper").textValue();
            if (!"SINGLE".equals(paper) && !"A4".equals(paper)) throw invalid("校准纸张须为单张或 A4");
            return new Configuration(device, driver, paper, identifier(raw, "configurationId"));
        }

        ObjectNode json() {
            return JSON.createObjectNode().put("device", device).put("driver", driver)
                .put("paper", paper).put("configurationId", configurationId);
        }

        byte[] digest() {
            try {
                return MessageDigest.getInstance("SHA-256").digest(json().toString().getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("无法计算标签设备组合摘要", unavailable);
            }
        }

        private static String identifier(JsonNode raw, String key) {
            String value = raw.path(key).textValue();
            if (value == null || value.isBlank() || !value.equals(value.strip())
                || value.codePointCount(0, value.length()) > 128 || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.codePoints().anyMatch(ch -> !Character.isLetterOrDigit(ch) && " _-.,()+/#".indexOf(ch) < 0)) {
                throw invalid("设备、驱动和配置标识须为单行非敏感名称或编号");
            }
            return value;
        }
    }

    static TenantLifecycleFenceException unavailable() {
        return new TenantLifecycleFenceException("资产标签校准版本、设备组合或实测证据不可核");
    }

    private static BusinessException invalid(String reason) {
        return new BusinessException(4002, reason, HttpStatus.BAD_REQUEST);
    }
}
