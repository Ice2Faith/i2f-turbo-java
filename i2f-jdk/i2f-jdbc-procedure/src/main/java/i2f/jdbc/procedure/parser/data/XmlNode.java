package i2f.jdbc.procedure.parser.data;

import i2f.reference.Reference;
import i2f.xml.XmlUtil;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Ice2Faith
 * @date 2025/1/20 9:27
 */
@Data
@NoArgsConstructor
public class XmlNode {
    protected NodeType nodeType;
    protected String tagName;
    protected Map<String, String> tagAttrMap;
    protected Map<String, List<String>> attrFeatureMap;
    protected String tagBody;
    protected String textBody;
    protected List<XmlNode> children;
    protected String locationFile;
    protected int locationLineNumber = -1;
    protected String nodeLocation;

    /**
     * 懒计算，用到时在计算，避免内存占用
     *
     * @return
     */
    public String getTagBody() {
        if (tagBody != null) {
            return tagBody;
        }
        tagBody = extraNodeTagBody(this);
        return tagBody;
    }

    /**
     * 懒计算，用到时在计算，避免内存占用
     *
     * @return
     */
    public String getTextBody() {
        if (textBody != null) {
            return textBody;
        }
        textBody = extraNodeTextBody(this);
        return textBody;
    }


    /**
     * XML 节点的属性常量优化使用
     * 这两个字段由执行器自动维护管理
     * 一旦进入了优化器模块， attrConstValueMap 保证始终有值 Optional
     * 但是 Optional 内部的 Reference 如果有值 Reference.isValue()，则表示进行了常量优化，否则 !Reference.isValue()没有常量优化
     * 如果进行了常量优化，则 attrConstFeatureMap 中保存的就是不能被常量优化的 features 修饰符
     */
    protected transient volatile Map<String, Optional<Reference<Object>>> attrConstValueMap = null;
    protected transient volatile Map<String, List<String>> attrConstFeatureMap = null;

    public Map<String, Optional<Reference<Object>>> requireAttrConstValueMap() {
        if (attrConstValueMap != null) {
            return attrConstValueMap;
        }
        synchronized (this) {
            if (attrConstValueMap == null) {
                attrConstValueMap = new ConcurrentHashMap<>();
            }
        }
        return attrConstValueMap;
    }

    public Map<String, List<String>> requireAttrConstFeatureMap() {
        if (attrConstFeatureMap != null) {
            return attrConstFeatureMap;
        }
        synchronized (this) {
            if (attrConstFeatureMap == null) {
                attrConstFeatureMap = new ConcurrentHashMap<>();
            }
        }
        return attrConstFeatureMap;
    }

    public static enum NodeType {
        ELEMENT,
        TEXT,
        CDATA
    }

    public static String getNodeLocation(XmlNode node) {
        if (node == null) {
            return "";
        }
        String ret = node.getNodeLocation();
        if (ret != null) {
            return ret;
        }
        ret = "" + node.getLocationFile() + ":" + node.getLocationLineNumber() + ":" + node.getTagName() + "";
        node.setNodeLocation(ret);
        return ret;
    }

    public static String getNodeLocation(XmlNode node, Integer lineNumber) {
        if (lineNumber == null || lineNumber < 0) {
            return getNodeLocation(node);
        }
        if (node == null) {
            return "";
        }
        String ret = "" + node.getLocationFile() + ":" + lineNumber + ":" + node.getTagName() + "";
        return ret;
    }

    public static String extraNodeTagBody(XmlNode node) {
        return extraNodeTagBody(node, true);
    }

    public static String extraNodeTagBody(XmlNode node, boolean excludeRootTag) {
        StringBuilder builder = new StringBuilder();
        extraNodeTagBodyNext(node, builder, excludeRootTag);
        return builder.toString();
    }

    public static void extraNodeTagBodyNext(XmlNode node, StringBuilder builder, boolean excludeTag) {
        NodeType nodeType = node.getNodeType();
        if (nodeType == NodeType.ELEMENT) {
            if (excludeTag) {
                List<XmlNode> children = node.getChildren();
                if (children != null && !children.isEmpty()) {
                    for (XmlNode item : children) {
                        extraNodeTagBodyNext(item, builder, false);
                    }
                }
            } else {
                builder.append("<").append(node.getTagName());
                Map<String, String> attrMap = node.getTagAttrMap();
                if (attrMap != null) {
                    for (Map.Entry<String, String> entry : attrMap.entrySet()) {
                        String attrName = entry.getKey();
                        builder.append(" ").append(attrName);
                        List<String> features = node.getAttrFeatureMap().get(attrName);
                        if (features != null && !features.isEmpty()) {
                            builder.append(".").append(String.join(".", features));
                        }
                        String attrValue = entry.getValue();
                        if (attrValue == null) {
                            attrValue = "";
                        }
                        attrValue = XmlUtil.escapeXmlComponent(attrValue);
                        if (attrValue.contains("\"")) {
                            builder.append("='").append(attrValue).append("'");
                        } else {
                            builder.append("=\"").append(attrValue).append("\"");
                        }
                    }
                }
                List<XmlNode> children = node.getChildren();
                if (children != null && !children.isEmpty()) {
                    builder.append(">");
                    for (XmlNode item : children) {
                        extraNodeTagBodyNext(item, builder, false);
                    }
                    builder.append("</").append(node.getTagName()).append(">");
                } else {
                    builder.append("/>");
                }
            }

        } else if (nodeType == NodeType.TEXT) {
            builder.append(XmlUtil.escapeXml(node.textBody));
        } else if (nodeType == NodeType.CDATA) {
            builder.append(XmlUtil.escapeXml(node.textBody));
        }
    }


    public static String extraNodeTextBody(XmlNode node) {
        StringBuilder builder = new StringBuilder();
        extraNodeTextBodyNext(node, builder);
        return builder.toString();
    }

    public static void extraNodeTextBodyNext(XmlNode node, StringBuilder builder) {
        NodeType nodeType = node.getNodeType();
        if (nodeType == NodeType.ELEMENT) {
            List<XmlNode> children = node.getChildren();
            if (children != null && !children.isEmpty()) {
                for (XmlNode item : children) {
                    extraNodeTextBodyNext(item, builder);
                }
            }
        } else if (nodeType == NodeType.TEXT) {
            builder.append(XmlUtil.unescapeXml(node.textBody));
        } else if (nodeType == NodeType.CDATA) {
            builder.append(XmlUtil.unescapeXml(node.textBody));
        }
    }

}
