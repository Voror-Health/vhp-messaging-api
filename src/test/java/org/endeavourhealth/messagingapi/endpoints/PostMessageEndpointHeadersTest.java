package org.endeavourhealth.messagingapi.endpoints;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.endeavourhealth.common.cache.ParserPool;
import org.endeavourhealth.core.database.dal.audit.models.Exchange;
import org.endeavourhealth.core.database.dal.audit.models.HeaderKeys;
import org.hl7.fhir.instance.model.Bundle;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SFTP Reader posts its XML envelope with "Content-Type: text/xml". OpenEnvelope looks the content type up under
 * HeaderKeys.ContentType ("content-type"), so the header must be stored under that key whatever case it arrived in.
 */
class PostMessageEndpointHeadersTest {

    private static final String ENVELOPE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<Bundle xmlns=\"http://hl7.org/fhir\"><type value=\"collection\"/></Bundle>";

    @Test
    void contentTypeIsStoredUnderTheLowerCaseKey() {
        Exchange exchange = copy("Content-Type", "text/xml");

        assertEquals("text/xml", exchange.getHeader(HeaderKeys.ContentType));
        assertFalse(exchange.hasHeader("Content-Type"));
    }

    @Test
    void otherHeadersAreCopiedAsSentAndAuthorizationIsDropped() {
        MultivaluedMap<String, String> map = new MultivaluedHashMap<>();
        map.add(HeaderKeys.IsBulk, "true");
        map.add("Authorization", "Bearer x");
        Exchange exchange = copy(map);

        assertEquals("true", exchange.getHeader(HeaderKeys.IsBulk));
        assertFalse(exchange.hasHeader("Authorization"));
    }

    @Test
    void xmlEnvelopeParsesWithTheCopiedContentType() throws Exception {
        Exchange exchange = copy("Content-Type", "text/xml");

        //this is the call OpenEnvelope makes; with a null content type it used the JSON parser and failed
        Object parsed = new ParserPool().parse(exchange.getHeader(HeaderKeys.ContentType), ENVELOPE);
        assertInstanceOf(Bundle.class, parsed);
    }

    private static Exchange copy(String name, String value) {
        MultivaluedMap<String, String> map = new MultivaluedHashMap<>();
        map.add(name, value);
        return copy(map);
    }

    private static Exchange copy(MultivaluedMap<String, String> map) {
        HttpHeaders headers = (HttpHeaders) Proxy.newProxyInstance(HttpHeaders.class.getClassLoader(),
                new Class<?>[]{HttpHeaders.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getRequestHeaders" -> map;
                    case "getHeaderString" -> {
                        List<String> values = map.get((String) args[0]);
                        yield values == null ? null : String.join(",", values);
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        Exchange exchange = new Exchange();
        exchange.setHeaders(new HashMap<>());
        PostMessageEndpoint.copyRequestHeaders(headers, exchange);
        return exchange;
    }
}
