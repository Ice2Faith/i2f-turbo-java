package i2f.serialize.str.xml.impl;

import i2f.ai.std.agent.hitl.Xml2;
import i2f.reflect.RichConverter;
import i2f.serialize.std.str.xml.IXmlSerializer;
import i2f.typeof.token.TypeToken;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Type;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/15 14:07
 * @desc
 */
@Data
@NoArgsConstructor
public class Xml2Serializer implements IXmlSerializer {
    public static final Xml2Serializer INSTANCE = new Xml2Serializer();
    protected Xml2 xml2 = Xml2.INSTANCE;

    @Override
    public String serialize(Object data) {
        return xml2.toXml(data);
    }

    @Override
    public Object deserialize(String enc) {
        try {
            return xml2.parseXml(enc);
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    @Override
    public Object deserialize(String enc, Class<?> clazz) {
        try {
            Object obj = xml2.parseXml(enc);
            return RichConverter.convert(obj, clazz);
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    @Override
    public Object deserialize(String enc, Type type) {
        try {
            Object obj = xml2.parseXml(enc);
            return RichConverter.convert2Type(obj, type);
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    @Override
    public Object deserialize(String enc, TypeToken<Object> type) {
        try {
            Object obj = xml2.parseXml(enc);
            return RichConverter.convert(obj, type);
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    @Override
    public Object deserialize(String enc, Object type) {
        if (type instanceof TypeToken) {
            return deserialize(enc, (TypeToken) type);
        } else if (type instanceof Class) {
            return deserialize(enc, (Class) type);
        } else if (type instanceof Type) {
            return deserialize(enc, (Type) type);
        }
        throw new IllegalArgumentException("un-support deserialize to type: " + type);
    }

    @Override
    public Map<String, Object> deserializeAsMap(String enc) {
        try {
            return (Map<String, Object>) xml2.parseXml(enc);
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }
}
