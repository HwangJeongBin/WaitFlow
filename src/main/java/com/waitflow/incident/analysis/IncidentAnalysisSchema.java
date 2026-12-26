package com.waitflow.incident.analysis;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.List;

/** {@link IncidentAnalysis}에서 JSON Schema를 만들어 요청 형식과 결과 형식이 어긋나지 않게 한다. */
final class IncidentAnalysisSchema {

    private IncidentAnalysisSchema() {
    }

    static ObjectNode create() {
        return schema(IncidentAnalysis.class);
    }

    private static ObjectNode schema(Type type) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        if (type instanceof ParameterizedType list && list.getRawType() == List.class) {
            node.put("type", "array").set("items", schema(list.getActualTypeArguments()[0]));
            return node;
        }
        if (type == String.class) {
            return node.put("type", "string");
        }
        if (type == int.class || type == Integer.class) {
            return node.put("type", "integer");
        }
        if (type instanceof Class<?> enumType && enumType.isEnum()) {
            ArrayNode values = node.put("type", "string").putArray("enum");
            for (Object value : enumType.getEnumConstants()) {
                values.add(((Enum<?>) value).name());
            }
            return node;
        }
        if (type instanceof Class<?> recordType && recordType.isRecord()) {
            return object(node, recordType);
        }
        throw new IllegalArgumentException("Unsupported analysis field type: " + type);
    }

    private static ObjectNode object(ObjectNode node, Class<?> recordType) {
        node.put("type", "object").put("additionalProperties", false);
        ObjectNode properties = node.putObject("properties");
        ArrayNode required = node.putArray("required");
        for (RecordComponent component : recordType.getRecordComponents()) {
            ObjectNode property = schema(component.getGenericType());
            var description = component.getAccessor().getAnnotation(JsonPropertyDescription.class);
            if (description != null) {
                property.put("description", description.value());
            }
            properties.set(component.getName(), property);
            required.add(component.getName());
        }
        return node;
    }
}
