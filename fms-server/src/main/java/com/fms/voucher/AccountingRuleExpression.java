package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 规则试算和实际制证共用的受限表达式执行器。输入是已解析的规则树和确切事件版的字段契约。 */
final class AccountingRuleExpression {
    private static final int MAX_NODES = 1_000;
    private static final int MAX_DEPTH = 32;
    private static final int MAX_STEPS = 1_000_000;

    enum Grain { DOCUMENT, LINE, AGGREGATE }
    enum Scope { HEADER, LINE, GROUP }
    enum Type { AMOUNT, TEXT, DATE, BOOLEAN }
    enum Operator {
        ADD, SUBTRACT, MULTIPLY, DIVIDE, ROUND, ABS, MIN, MAX,
        IF, CASE, AND, OR, NOT, EQ, NE, GT, GE, LT, LE, IN
    }

    sealed interface Node permits Constant, Reference, Call, Sum { }
    record Constant(Type type, Object value) implements Node { }
    record Reference(Field field) implements Node { }
    record Call(Operator operator, List<Node> arguments) implements Node {
        Call { arguments = List.copyOf(arguments); }
    }
    // 集合身份由该事件版的 Schema 登记，不使用请求给出的任意查询或集合路径。
    record Sum(String collection, String fieldCode) implements Node { }
    record Field(Scope scope, String code) { }
    record Schema(Map<Field, Type> fields, Map<String, Map<String, Type>> collections) { }

    interface Input {
        Object field(Field field);
        Iterable<?> collectionField(String collection, String fieldCode);
    }

    /** 同批试算或制证的所有表达式共用一个预算，SUM逐行消耗，无法靠循环重新计数。 */
    static final class Budget {
        private int remaining = MAX_STEPS;

        void step() {
            if (remaining == 0) throw invalid("制证规则超过单次计算步数");
            remaining--;
        }
    }

    @FunctionalInterface
    private interface Evaluation {
        Object evaluate(Input input, Budget budget);
    }

    private record Typed(Type type, Evaluation calculation) {
        Object evaluate(Input input, Budget budget) {
            budget.step();
            return calculation.evaluate(input, budget);
        }
    }

    static final class Compiled {
        private final Typed root;

        private Compiled(Typed root) {
            this.root = root;
        }

        AccountingRuleAmount amount(Input input, Budget budget) {
            requireType(root, Type.AMOUNT);
            return (AccountingRuleAmount) root.evaluate(input, budget);
        }

        boolean condition(Input input, Budget budget) {
            requireType(root, Type.BOOLEAN);
            return (boolean) root.evaluate(input, budget);
        }
    }

    static Compiled compile(Node root, Type expected, Grain grain, Schema schema) {
        Typed typed = new Compiler(grain, schema).compile(root, 1);
        requireType(typed, expected);
        return new Compiled(typed);
    }

    private static final class Compiler {
        private final Grain grain;
        private final Schema schema;
        private int nodes;

        private Compiler(Grain grain, Schema schema) {
            this.grain = grain;
            this.schema = schema;
        }

        private Typed compile(Node node, int depth) {
            if (++nodes > MAX_NODES || depth > MAX_DEPTH) throw invalid("制证规则表达式过深或过长");
            if (node == null) throw invalid("制证规则缺少表达式节点");
            return switch (node) {
                case Constant constant -> {
                    Object value = checkedValue(constant.type(), constant.value());
                    yield new Typed(constant.type(), (input, budget) -> value);
                }
                case Reference reference -> reference(reference.field());
                case Sum sum -> sum(sum);
                case Call call -> compileCall(call, depth);
            };
        }

        private Typed reference(Field field) {
            Type type = schema.fields().get(field);
            if (type == null || field.scope() == Scope.LINE && grain != Grain.LINE
                || field.scope() == Scope.GROUP && grain != Grain.AGGREGATE
                || field.scope() == Scope.HEADER && grain == Grain.AGGREGATE) {
                throw invalid("制证规则引用的字段超出该事件版本或分录粒度");
            }
            return new Typed(type, (input, budget) -> checkedValue(type, input.field(field)));
        }

        private Typed sum(Sum sum) {
            var fields = schema.collections().get(sum.collection());
            if (grain == Grain.LINE || fields == null || fields.get(sum.fieldCode()) != Type.AMOUNT) {
                throw invalid("SUM须使用已登记的明细集合及金额字段");
            }
            return new Typed(Type.AMOUNT, (input, budget) -> {
                Iterable<?> values = input.collectionField(sum.collection(), sum.fieldCode());
                if (values == null) throw invalid("制证输入缺少已登记的明细集合");
                AccountingRuleAmount total = AccountingRuleAmount.ZERO;
                for (Object value : values) {
                    budget.step();
                    total = total.add((AccountingRuleAmount) checkedValue(Type.AMOUNT, value));
                }
                return total;
            });
        }

        private Typed compileCall(Call call, int depth) {
            var arguments = new ArrayList<Typed>();
            for (Node child : call.arguments()) arguments.add(compile(child, depth + 1));
            return switch (call.operator()) {
                case ADD, SUBTRACT, MULTIPLY, DIVIDE, MIN, MAX -> arithmetic(call.operator(), arguments);
                case ROUND -> rounded(arguments, call.arguments());
                case ABS -> {
                    requireCount(arguments, 1);
                    requireType(arguments.getFirst(), Type.AMOUNT);
                    yield new Typed(Type.AMOUNT, (input, budget) -> amount(arguments.getFirst(), input, budget).abs());
                }
                case EQ, NE, GT, GE, LT, LE, IN -> comparison(call.operator(), arguments);
                case AND, OR, NOT -> logic(call.operator(), arguments);
                case IF, CASE -> conditional(call.operator(), arguments);
            };
        }
    }

    private static Typed arithmetic(Operator operator, List<Typed> arguments) {
        requireCount(arguments, 2);
        arguments.forEach(value -> requireType(value, Type.AMOUNT));
        return new Typed(Type.AMOUNT, (input, budget) -> {
            AccountingRuleAmount left = amount(arguments.getFirst(), input, budget);
            AccountingRuleAmount right = amount(arguments.getLast(), input, budget);
            return switch (operator) {
                case ADD -> left.add(right);
                case SUBTRACT -> left.subtract(right);
                case MULTIPLY -> left.multiply(right);
                case DIVIDE -> left.divide(right);
                case MIN -> left.compareTo(right) <= 0 ? left : right;
                case MAX -> left.compareTo(right) >= 0 ? left : right;
                default -> throw new IllegalStateException();
            };
        });
    }

    private static Typed rounded(List<Typed> arguments, List<Node> nodes) {
        requireCount(arguments, 2);
        requireType(arguments.getFirst(), Type.AMOUNT);
        if (!(nodes.getLast() instanceof Constant digits) || digits.type() != Type.AMOUNT
            || !(digits.value() instanceof BigDecimal scale)) throw invalid("ROUND须在规则版本中指定固定位数");
        int places;
        try {
            places = scale.intValueExact();
        } catch (ArithmeticException malformed) {
            throw invalid("ROUND的位数必须为整数");
        }
        AccountingRuleAmount.requireScale(places);
        return new Typed(Type.AMOUNT, (input, budget) -> amount(arguments.getFirst(), input, budget).round(places));
    }

    private static Typed comparison(Operator operator, List<Typed> arguments) {
        if (operator != Operator.IN) requireCount(arguments, 2);
        else if (arguments.size() < 2) throw invalid("IN须指定比较值和备选项");
        Type type = arguments.getFirst().type();
        arguments.forEach(argument -> requireType(argument, type));
        return new Typed(Type.BOOLEAN, (input, budget) -> {
            Object left = arguments.getFirst().evaluate(input, budget);
            Iterator<Typed> right = arguments.listIterator(1);
            if (operator == Operator.IN) {
                while (right.hasNext()) if (compare(type, left, right.next().evaluate(input, budget)) == 0) return true;
                return false;
            }
            int result = compare(type, left, right.next().evaluate(input, budget));
            return switch (operator) {
                case EQ -> result == 0;
                case NE -> result != 0;
                case GT -> result > 0;
                case GE -> result >= 0;
                case LT -> result < 0;
                case LE -> result <= 0;
                default -> throw new IllegalStateException();
            };
        });
    }

    private static Typed logic(Operator operator, List<Typed> arguments) {
        requireCount(arguments, operator == Operator.NOT ? 1 : 2);
        arguments.forEach(value -> requireType(value, Type.BOOLEAN));
        return new Typed(Type.BOOLEAN, (input, budget) -> {
            boolean left = (boolean) arguments.getFirst().evaluate(input, budget);
            return switch (operator) {
                case NOT -> !left;
                case AND -> left && (boolean) arguments.getLast().evaluate(input, budget);
                case OR -> left || (boolean) arguments.getLast().evaluate(input, budget);
                default -> throw new IllegalStateException();
            };
        });
    }

    private static Typed conditional(Operator operator, List<Typed> arguments) {
        if (operator == Operator.IF) requireCount(arguments, 3);
        if (arguments.size() < 3 || arguments.size() % 2 == 0) throw invalid("条件表达式须有完整分支和默认值");
        Typed fallback = arguments.getLast();
        for (int index = 0; index < arguments.size() - 1; index += 2) {
            requireType(arguments.get(index), Type.BOOLEAN);
            requireType(arguments.get(index + 1), fallback.type());
        }
        return new Typed(fallback.type(), (input, budget) -> {
            for (int index = 0; index < arguments.size() - 1; index += 2) {
                if ((boolean) arguments.get(index).evaluate(input, budget)) {
                    return arguments.get(index + 1).evaluate(input, budget);
                }
            }
            return fallback.evaluate(input, budget);
        });
    }

    private static AccountingRuleAmount amount(Typed value, Input input, Budget budget) {
        return (AccountingRuleAmount) value.evaluate(input, budget);
    }

    private static Object checkedValue(Type type, Object value) {
        boolean match = switch (type) {
            case AMOUNT -> value instanceof BigDecimal;
            case TEXT -> value instanceof String;
            case DATE -> value instanceof LocalDate;
            case BOOLEAN -> value instanceof Boolean;
        };
        if (!match) throw invalid("制证规则输入值与登记的字段类型不符");
        return type == Type.AMOUNT ? AccountingRuleAmount.of((BigDecimal) value) : value;
    }

    private static int compare(Type type, Object left, Object right) {
        return switch (type) {
            case AMOUNT -> ((AccountingRuleAmount) left).compareTo((AccountingRuleAmount) right);
            case TEXT -> ((String) left).compareTo((String) right);
            case DATE -> ((LocalDate) left).compareTo((LocalDate) right);
            case BOOLEAN -> Boolean.compare((boolean) left, (boolean) right);
        };
    }

    private static void requireCount(List<Typed> arguments, int count) {
        if (arguments.size() != count) throw invalid("制证规则表达式的参数个数无效");
    }

    private static void requireType(Typed expression, Type expected) {
        if (expression.type() != expected) throw invalid("制证规则表达式的参数类型无效");
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(2403, message, HttpStatus.BAD_REQUEST);
    }
}
