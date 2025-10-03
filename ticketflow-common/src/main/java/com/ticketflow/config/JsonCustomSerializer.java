package com.ticketflow.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * 自定义 Json 空值序列化修饰器。
 * <p>
 * 仅对字符串（{@code null -> ""}）与集合/数组（{@code null -> []}）做前端友好兜底；
 * 不再将 {@code Number}、{@code Boolean}、{@code Date} 的 {@code null} 篡改为 {@code ""} 或 {@code false}，
 * 保持 JSON 类型契约一致并确保 Feign 反序列化安全。
 */
public class JsonCustomSerializer extends BeanSerializerModifier {

    private static final JsonSerializer<Object> EMPTY_STRING_SERIALIZER = new JsonSerializer<>() {
        @Override
        public void serialize(Object value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            gen.writeString("");
        }
    };

    private static final JsonSerializer<Object> EMPTY_ARRAY_SERIALIZER = new JsonSerializer<>() {
        @Override
        public void serialize(Object value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            gen.writeStartArray();
            gen.writeEndArray();
        }
    };

    @Override
    public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription beanDesc,
                                                     List<BeanPropertyWriter> beanProperties) {
        for (BeanPropertyWriter writer : beanProperties) {
            JsonSerializer<Object> js = judgeType(writer);
            if (js != null) {
                writer.assignNullSerializer(js);
            }
        }
        return beanProperties;
    }

    public JsonSerializer<Object> judgeType(BeanPropertyWriter writer) {
        JavaType javaType = writer.getType();
        Class<?> clazz = javaType.getRawClass();
        if (CharSequence.class.isAssignableFrom(clazz)) {
            return EMPTY_STRING_SERIALIZER;
        }
        if (clazz.isArray() || Collection.class.isAssignableFrom(clazz)) {
            return EMPTY_ARRAY_SERIALIZER;
        }
        return null;
    }
}
