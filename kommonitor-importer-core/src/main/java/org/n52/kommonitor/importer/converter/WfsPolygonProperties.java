package org.n52.kommonitor.importer.converter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/** Offline XML preparation and preservation of repeated polygon properties before GeoTools decoding. */
final class WfsPolygonProperties {

    private static final String GML = "http://www.opengis.net/gml";

    private WfsPolygonProperties() {}

    static InputStream normalize(InputStream source, String encoding, boolean ignoreSchemaHints) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> {
            throw new SAXException("External XML resources denied");
        });
        // Analysis admission bounds source bytes; keep its deadline active during DOM input too.
        FilterInputStream checked = new FilterInputStream(source) {
            @Override
            public int read() throws IOException {
                AnalysisBudget.check();
                return super.read();
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                AnalysisBudget.check();
                return super.read(bytes, offset, length);
            }
        };
        Document document = builder.parse(checked);
        if (!"FeatureCollection".equals(document.getDocumentElement().getLocalName())
                || !"http://www.opengis.net/wfs"
                        .equals(document.getDocumentElement().getNamespaceURI())) {
            throw new SAXException("WFS FeatureCollection required");
        }
        if (ignoreSchemaHints) {
            NodeList elements = document.getElementsByTagName("*");
            for (int i = 0; i < elements.getLength(); i++) {
                Element element = (Element) elements.item(i);
                AnalysisBudget.check();
                if (XMLConstants.W3C_XML_SCHEMA_NS_URI.equals(element.getNamespaceURI())
                        || "http://www.w3.org/2001/XInclude".equals(element.getNamespaceURI())) {
                    throw new SAXException("External XML instructions denied");
                }
                element.removeAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "schemaLocation");
                element.removeAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "noNamespaceSchemaLocation");
            }
        }
        // boundedBy is geometry metadata, not a user attribute. Its CRS is not JSON serializable.
        NodeList bounds = document.getElementsByTagNameNS(GML, "boundedBy");
        while (bounds.getLength() > 0) {
            Node bound = bounds.item(0);
            bound.getParentNode().removeChild(bound);
        }
        // Snapshot before moving nodes, since DOM NodeLists are live.
        List<Element> polygons = new ArrayList<>();
        NodeList nodes = document.getElementsByTagNameNS(GML, "Polygon");
        for (int i = 0; i < nodes.getLength(); i++) {
            polygons.add((Element) nodes.item(i));
        }
        Map<Node, Map<String, List<Element>>> groups = new IdentityHashMap<>();
        for (Element polygon : polygons) {
            if (!(polygon.getParentNode() instanceof Element property) || GML.equals(property.getNamespaceURI())) {
                continue;
            }
            long children = 0;
            for (Node child = property.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element) {
                    children++;
                }
            }
            if (children != 1) {
                continue;
            }
            groups.computeIfAbsent(property.getParentNode(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(property.getNamespaceURI() + "|" + property.getLocalName(), k -> new ArrayList<>())
                    .add(property);
        }
        Set<String> multiProperties = new HashSet<>();
        for (Map<String, List<Element>> byName : groups.values()) {
            for (List<Element> properties : byName.values()) {
                if (properties.size() > 1) {
                    multiProperties.add(propertyKey(properties.get(0)));
                }
            }
        }
        // Keep a consistent geometry binding across all features of the same application type.
        for (Map<String, List<Element>> byName : groups.values()) {
            for (List<Element> properties : byName.values()) {
                if (multiProperties.contains(propertyKey(properties.get(0)))) {
                    Element first = properties.get(0);
                    Element multi = document.createElementNS(GML, "gml:MultiPolygon");
                    Element polygon = (Element)
                            first.getElementsByTagNameNS(GML, "Polygon").item(0);
                    if (polygon.hasAttribute("srsName")) {
                        multi.setAttribute("srsName", polygon.getAttribute("srsName"));
                    }
                    for (Element property : properties) {
                        Element part = (Element)
                                property.getElementsByTagNameNS(GML, "Polygon").item(0);
                        Element member = document.createElementNS(GML, "gml:polygonMember");
                        member.appendChild(part);
                        multi.appendChild(member);
                        if (property != first) {
                            property.getParentNode().removeChild(property);
                        }
                    }
                    first.appendChild(multi);
                }
            }
        }
        TransformerFactory transformers = TransformerFactory.newInstance();
        transformers.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        transformers.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        transformers.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        Transformer transformer = transformers.newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, encoding == null ? "UTF-8" : encoding);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        transformer.transform(new DOMSource(document), new StreamResult(bytes));
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    private static String propertyKey(Element property) {
        Element feature = (Element) property.getParentNode();
        return feature.getNamespaceURI() + "|" + feature.getLocalName() + "/" + property.getNamespaceURI() + "|"
                + property.getLocalName();
    }
}
