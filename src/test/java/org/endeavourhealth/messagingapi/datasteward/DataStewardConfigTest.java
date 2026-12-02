package org.endeavourhealth.messagingapi.datasteward;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class DataStewardConfigTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String s) throws Exception {
        return MAPPER.readTree(s);
    }

    @Test
    void takesCasdoorCredentialsFromAuthRowByDefault() throws Exception {
        DataStewardConfig config = DataStewardConfig.fromJson(
                json("{\"url\":\"https://ds/vhp-datasteward/machine-api\"}"),
                json("{\"casdoor-endpoint\":\"https://casdoor\",\"client-id\":\"cid\",\"client-secret\":\"sec\",\"org-name\":\"o\"}"));

        assertEquals("https://ds/vhp-datasteward/machine-api", config.url());
        assertEquals("https://casdoor", config.casdoorEndpoint());
        assertEquals("cid", config.clientId());
        assertEquals("sec", config.clientSecret());
        assertEquals(Duration.ofMinutes(5), config.cacheTtl());
        assertEquals(Duration.ofSeconds(30), config.timeout());
        assertFalse(config.toString().contains("sec\""), "secret must not be logged");
        assertFalse(config.toString().contains("=sec"), "secret must not be logged");
    }

    @Test
    void datastewardRowOverridesAuthRow() throws Exception {
        DataStewardConfig config = DataStewardConfig.fromJson(
                json("{\"url\":\"u\",\"client-id\":\"svc\",\"client-secret\":\"svc-secret\",\"cache-seconds\":60,\"timeout-seconds\":5}"),
                json("{\"casdoor-endpoint\":\"https://casdoor\",\"client-id\":\"cid\",\"client-secret\":\"sec\"}"));

        assertEquals("svc", config.clientId());
        assertEquals("svc-secret", config.clientSecret());
        assertEquals("https://casdoor", config.casdoorEndpoint());
        assertEquals(Duration.ofSeconds(60), config.cacheTtl());
        assertEquals(Duration.ofSeconds(5), config.timeout());
    }

    @Test
    void serviceUserComesOnlyFromDatastewardRow() throws Exception {
        JsonNode auth = json("{\"casdoor-endpoint\":\"e\",\"client-id\":\"c\",\"client-secret\":\"s\",\"username\":\"not-me\",\"password\":\"x\"}");

        DataStewardConfig clientCreds = DataStewardConfig.fromJson(json("{\"url\":\"u\"}"), auth);
        assertNull(clientCreds.username(), "username in the shared auth row must not be picked up");

        DataStewardConfig serviceUser = DataStewardConfig.fromJson(
                json("{\"url\":\"u\",\"username\":\"svc\",\"password\":\"pw\"}"), auth);
        assertEquals("svc", serviceUser.username());
        assertEquals("pw", serviceUser.password());
        assertTrue(serviceUser.toString().contains("password as svc"));
        assertFalse(serviceUser.toString().contains("pw"), "password must not be logged");

        assertThrows(IllegalStateException.class,
                () -> DataStewardConfig.fromJson(json("{\"url\":\"u\",\"username\":\"svc\"}"), auth));
    }

    @Test
    void urlIsRequired() {
        assertThrows(IllegalStateException.class, () -> DataStewardConfig.fromJson(
                json("{}"), json("{\"casdoor-endpoint\":\"e\",\"client-id\":\"c\",\"client-secret\":\"s\"}")));
    }

    @Test
    void credentialsAreRequired() {
        assertThrows(IllegalStateException.class, () -> DataStewardConfig.fromJson(json("{\"url\":\"u\"}"), null));
    }
}
