package com.ticketflow.config;

import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser.Feature;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.core.Ordered;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.TimeZone;

/**
 * Jackson 全局配置。
 * <p>
 * 标准化要点：
 * 1. 使用线程安全的 {@link DateTimeFormatter} 替代每次 new {@code SimpleDateFormat}；
 * 2. 仅将 64 位 {@code Long} / {@code BigInteger} 序列化为字符串以消除前端 JS Number 精度丢失，
 *    不再开启全局 {@code WRITE_NUMBERS_AS_STRINGS}（避免把 {@code Integer} 状态码、分页计数等变成字符串）；
 * 3. 合并为单一 {@link SimpleModule} 注册。
 */
public class JacksonCustom implements Jackson2ObjectMapperBuilderCustomizer, Ordered {

    private static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";
    private static final String DATE_PATTERN = "yyyy-MM-dd";
    private static final String TIME_PATTERN = "HH:mm:ss";

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern(DATE_PATTERN);
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern(TIME_PATTERN);

    @Override
    public void customize(Jackson2ObjectMapperBuilder builder) {
        builder.serializationInclusion(Include.ALWAYS);

        // 允许单引号、允许不带引号的字段名称
        builder.featuresToEnable(Feature.ALLOW_SINGLE_QUOTES);
        builder.featuresToEnable(Feature.ALLOW_UNQUOTED_FIELD_NAMES);

        SimpleModule customModule = new SimpleModule("TicketFlowCustomModule");
        customModule.setSerializerModifier(new JsonCustomSerializer());

        // Long / BigInteger 转 String 防止前端 JS 53 位精度丢失，保留 Integer/Double 原生数字类型
        customModule.addSerializer(Long.class, ToStringSerializer.instance);
        customModule.addSerializer(Long.TYPE, ToStringSerializer.instance);
        customModule.addSerializer(BigInteger.class, ToStringSerializer.instance);

        // Date 序列化（线程安全 DateTimeFormatter）与反序列化
        customModule.addSerializer(Date.class, new JsonSerializer<>() {
            @Override
            public void serialize(Date value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
                String formatted = DATE_TIME_FORMATTER.format(
                        value.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime());
                gen.writeString(formatted);
            }
        });
        customModule.addDeserializer(Date.class, new DateJsonDeserializer());

        // Java 8+ 时间类型序列化与反序列化
        customModule.addSerializer(LocalDateTime.class, new LocalDateTimeSerializer(DATE_TIME_FORMATTER));
        customModule.addDeserializer(LocalDateTime.class, new LocalDateTimeDeserializer(DATE_TIME_FORMATTER));
        customModule.addSerializer(LocalDate.class, new LocalDateSerializer(DATE_FORMATTER));
        customModule.addDeserializer(LocalDate.class, new LocalDateDeserializer(DATE_FORMATTER));
        customModule.addSerializer(LocalTime.class, new LocalTimeSerializer(TIME_FORMATTER));
        customModule.addDeserializer(LocalTime.class, new LocalTimeDeserializer(TIME_FORMATTER));

        builder.modules(customModule);

        builder.timeZone(TimeZone.getDefault());
        builder.featuresToDisable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        builder.featuresToEnable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS.mappedFeature());
    }

    @Override
    public int getOrder() {
        return 1;
    }
}