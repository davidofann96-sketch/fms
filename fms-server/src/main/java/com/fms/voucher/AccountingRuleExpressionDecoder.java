package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.AccountingRuleExpression.Call;
import com.fms.voucher.AccountingRuleExpression.Constant;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Node;
import com.fms.voucher.AccountingRuleExpression.Operator;
import com.fms.voucher.AccountingRuleExpression.Reference;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRuleExpression.Sum;
import com.fms.voucher.AccountingRuleExpression.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import org.springframework.http.HttpStatus;

/** 将存储的表达式解码为受限结构，由既有解释器按确切事件版核查字段和类型。 */
final class AccountingRuleExpressionDecoder {
    // 与 AccountingRuleExpression 编译上限一致，在递归构造规则树之前限制解析规模。
    private static final int MAX_NODES = 1_000;
    private static final int MAX_DEPTH = 32;

    private int nodes;

    private AccountingRuleExpressionDecoder() { }

    static Node decode(JsonNode expression) {
        return new AccountingRuleExpressionDecoder().readNode(expression, 1);
    }

    private Node readNode(JsonNode expression, int depth) {
        if (++nodes > MAX_NODES || depth > MAX_DEPTH) {
            throw invalid("制证规则表达式过深或过长");
        }
        if (expression == null || !expression.isObject() || expression.size() != 2) {
            throw invalid("制证规则表达式节点结构无效");
        }
        if (expression.has("type") && expression.has("value")) {
            Type type = readEnum(Type.class, expression.get("type"));
            return new Constant(type, readConstant(type, expression.get("value")));
        }
        if (expression.has("scope") && expression.has("fieldCode")) {
            Scope scope = readEnum(Scope.class, expression.get("scope"));
            return new Reference(new Field(scope, readName(expression.get("fieldCode"))));
        }
        if (expression.has("collection") && expression.has("fieldCode")) {
            return new Sum(readName(expression.get("collection")), readName(expression.get("fieldCode")));
        }
        if (expression.has("operator") && expression.has("arguments")) {
            Operator operator = readEnum(Operator.class, expression.get("operator"));
            JsonNode arguments = expression.get("arguments");
            if (!arguments.isArray()) throw invalid("制证规则表达式的参数须为数组");
            var children = new ArrayList<Node>();
            for (JsonNode child : arguments) {
                children.add(readNode(child, depth + 1));
            }
            return new Call(operator, children);
        }
        throw invalid("制证规则表达式节点结构无效");
    }

    private static Object readConstant(Type type, JsonNode value) {
        try {
            return switch (type) {
                case AMOUNT -> readAmount(value);
                case TEXT -> readText(value);
                case DATE -> LocalDate.parse(readText(value));
                case BOOLEAN -> {
                    if (!value.isBoolean()) throw invalid("制证规则布尔常量无效");
                    yield value.booleanValue();
                }
            };
        } catch (NumberFormatException | DateTimeParseException ex) {
            throw invalid("制证规则金额或日期常量格式无效");
        }
    }

    private static BigDecimal readAmount(JsonNode value) {
        // 只采用原十进制文本或精确数值节点，避免二进制浮点改变半分边界。
        if (value.isTextual()) return new BigDecimal(value.textValue());
        if (value.isIntegralNumber() || value.isBigDecimal()) return value.decimalValue();
        throw invalid("制证规则金额常量须为精确十进制数");
    }

    private static String readText(JsonNode value) {
        if (!value.isTextual()) throw invalid("制证规则表达式字段须为文本");
        return value.textValue();
    }

    private static String readName(JsonNode value) {
        String name = readText(value);
        if (name.isBlank()) throw invalid("制证规则表达式字段或集合编码不能为空");
        return name;
    }

    private static <E extends Enum<E>> E readEnum(Class<E> type, JsonNode value) {
        String code = readText(value);
        try {
            return Enum.valueOf(type, code);
        } catch (IllegalArgumentException ex) {
            throw invalid("制证规则表达式包含未知类型、作用域或运算符");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(2403, message, HttpStatus.BAD_REQUEST);
    }
}
