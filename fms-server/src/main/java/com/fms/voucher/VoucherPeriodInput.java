package com.fms.voucher;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import java.io.IOException;

public final class VoucherPeriodInput extends JsonDeserializer<Integer> {
    static final int FIRST_YEAR = 1;
    static final int FIRST_DATED_YEAR = 1000;
    static final int LAST_YEAR = 9999;
    static final int FIRST_MONTH = 1;
    static final int LAST_MONTH = 12;

    static boolean isYear(int year) {
        return year >= FIRST_YEAR && year <= LAST_YEAR;
    }

    static boolean isDatedYear(int year) {
        return year >= FIRST_DATED_YEAR && year <= LAST_YEAR;
    }

    static boolean isMonth(int month) {
        return month >= FIRST_MONTH && month <= LAST_MONTH;
    }

    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            return context.reportInputMismatch(Integer.class, "凭证年度和月份须使用整数");
        }
        return parser.getIntValue();
    }
}
