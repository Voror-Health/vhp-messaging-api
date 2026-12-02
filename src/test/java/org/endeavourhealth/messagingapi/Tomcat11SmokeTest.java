package org.endeavourhealth.messagingapi;

import com.sun.net.httpserver.HttpServer;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.endeavourhealth.messagingapi.datasteward.DataStewardClient;
import org.endeavourhealth.messagingapi.datasteward.ServiceTokenProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deploys the webapp (real web.xml and META-INF/context.xml) on an embedded Tomcat 11 and calls it over HTTP.
 *
 * <p>The Casdoor valve named in context.xml is replaced on the test classpath by a stand-in that takes the
 * user/roles from X-Test-* headers. DataSteward is a local HTTP stub. There is no config DB, so endpoints
 * that need the Endeavour databases are only exercised up to the point where they would hit them.</p>
 */
@Timeout(120)
class Tomcat11SmokeTest {

    private static Tomcat tomcat;
    private static HttpServer dataSteward;
    private static String base;
    private static final List<String> dpaQueries = new CopyOnWriteArrayList<>();
    private static volatile String dpaAnswer = "true";
    private static final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll
    static void start(@TempDir Path tempDir) throws Exception {
        dataSteward = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dataSteward.createContext("/vhp-datasteward/machine-api/organisation/hasDPA", exchange -> {
            dpaQueries.add(exchange.getRequestURI().getRawQuery());
            byte[] body = dpaAnswer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        dataSteward.start();

        tomcat = new Tomcat();
        tomcat.setBaseDir(tempDir.toString());
        tomcat.setPort(0);
        tomcat.getConnector();
        Context ctx = tomcat.addWebapp("/eds-api", new File("src/main/webapp").getAbsolutePath());
        ctx.setParentClassLoader(Tomcat11SmokeTest.class.getClassLoader());
        tomcat.start();
        assertEquals("STARTED", ctx.getStateName(), "webapp failed to start - see log");

        base = "http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/eds-api";

        // No config DB in tests, so StartupConfig could not configure DataSteward; point it at the stub.
        ServiceTokenProvider tokens = new ServiceTokenProvider() {
            public String getAccessToken() {
                return "test-token";
            }

            public void invalidate() {
            }
        };
        String dsUrl = "http://127.0.0.1:" + dataSteward.getAddress().getPort() + "/vhp-datasteward/machine-api";
        DataStewardClient.initialise(new DataStewardClient(HttpClient.newHttpClient(), dsUrl, tokens,
                Duration.ZERO, Duration.ofSeconds(5), Clock.systemUTC()));
    }

    @AfterAll
    static void stop() throws Exception {
        DataStewardClient.shutdown();
        if (tomcat != null) {
            tomcat.stop();
            tomcat.destroy();
        }
        if (dataSteward != null) {
            dataSteward.stop(0);
        }
    }

    private static HttpRequest.Builder request(String path, String user, String roles) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
        if (user != null) {
            b.header("X-Test-User", user);
        }
        if (roles != null) {
            b.header("X-Test-Roles", roles);
        }
        return b;
    }

    private static HttpResponse<String> send(HttpRequest r) throws Exception {
        return http.send(r, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void unauthenticatedRequestIsRejectedByValve() throws Exception {
        HttpResponse<String> r = send(request("/api/hasDpa?odsCode=F82001", null, null).GET().build());
        assertEquals(401, r.statusCode());
    }

    @Test
    void hasDpaEndpointAnswersFromDataSteward() throws Exception {
        dpaAnswer = "true";
        HttpResponse<String> r = send(request("/api/hasDpa?odsCode=F82001", "sftp-reader", "vhp_service").GET().build());

        assertEquals(200, r.statusCode(), r.body());
        assertEquals("{\"hasDPA\":true}", r.body());
        assertTrue(dpaQueries.contains("organisationId=F82001"));
    }

    @Test
    void machineApiMappingWorks() throws Exception {
        dpaAnswer = "false";
        HttpResponse<String> r = send(request("/machine-api/hasDpa?odsCode=Y99999", "sftp-reader", "vhp_service").GET().build());

        assertEquals(200, r.statusCode(), r.body());
        assertEquals("{\"hasDPA\":false}", r.body());
    }

    @Test
    void rolesAllowedIsEnforced() throws Exception {
        HttpResponse<String> r = send(request("/api/PostMessage", "someone", "vhp_service")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());
        assertEquals(403, r.statusCode(), r.body());
    }

    @Test
    void postMessageIsRetiredWhateverIsSent() throws Exception {
        // as the SFTP Reader would post (text/xml), and as a JSON client would
        for (String contentType : new String[]{"text/xml", "application/json"}) {
            HttpResponse<String> r = send(request("/api/PostMessage", "someone", "vhp_service,vhp_messaging_post")
                    .header("Content-Type", contentType)
                    .POST(HttpRequest.BodyPublishers.ofString("<envelope/>")).build());

            assertEquals(410, r.statusCode(), r.body());
            assertTrue(r.body().contains("\"error\":\"endpoint_retired\""), r.body());
            assertTrue(r.body().contains("has been retired"), r.body());
            assertTrue(r.body().contains("PostMessageAsync"), r.body());
        }

        // no DPA lookup, so the pipeline did not run
        HttpResponse<String> machine = send(request("/machine-api/PostMessage", "someone", "vhp_service,vhp_messaging_post")
                .POST(HttpRequest.BodyPublishers.noBody()).build());
        assertEquals(410, machine.statusCode(), machine.body());
    }

    @Test
    void postMessageAsyncAcceptsXmlEnvelopeLikeTheSftpReader() throws Exception {
        // The SFTP Reader posts the EDS envelope as text/xml. PostMessageAsync has no @Consumes, so any
        // media type must reach the method - a 415 here would mean the reader can never deliver a batch.
        // With no config DB the method then fails on the missing pipeline, as in getDataRoleCheck.
        HttpResponse<String> r = send(request("/api/PostMessageAsync", "sftp-reader", "vhp_service,vhp_messaging_post")
                .header("Content-Type", "text/xml")
                .POST(HttpRequest.BodyPublishers.ofString("<envelope/>")).build());

        assertNotEquals(415, r.statusCode(), r.body());
        assertEquals(500, r.statusCode(), r.body());
        assertTrue(r.body().contains("api configuration not set"), r.body());
    }

    @Test
    void getDataRoleCheck() throws Exception {
        HttpResponse<String> denied = send(request("/api/GetData", "someone", "vhp_service").GET().build());
        assertEquals(403, denied.statusCode(), denied.body());

        // with the role the request reaches the endpoint, which then needs the 'api' pipeline config
        // (ConfigWrapper) from the config DB - not available in this test
        HttpResponse<String> allowed = send(request("/api/GetData", "someone", "vhp_service,vhp_messaging_get").GET().build());
        assertEquals(500, allowed.statusCode());
        assertTrue(allowed.body().contains("api configuration not set"), allowed.body());
    }

    @Test
    void postFileParsesMultipartAndChecksDpaWithDataSteward() throws Exception {
        dpaAnswer = "false";
        String boundary = "----smoketest";
        String body = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"folder\\extract.csv\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n"
                + "a,b,c\r\n1,2,3\r\n"
                + "--" + boundary + "--\r\n";

        HttpResponse<String> r = send(request("/api/PostFile?organisationId=F82001_09A", "sftp-reader", "vhp_service,dds_messaging_post_file")
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());

        assertEquals(405, r.statusCode(), r.body());
        // message text unchanged from the original (it reports the id as sent)...
        assertEquals("No DPA for publishing organisation: F82001_09A", r.body());
        // ...but the DPA is checked for the parent organisation
        assertTrue(dpaQueries.contains("organisationId=F82001"), dpaQueries.toString());
    }

    @Test
    void postFileRejectsNonMultipart() throws Exception {
        HttpResponse<String> r = send(request("/api/PostFile?organisationId=F82001", "sftp-reader", "vhp_service,dds_messaging_post_file")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());
        // Jersey rejects the wrong media type before the endpoint (@Consumes multipart/form-data)
        assertEquals(415, r.statusCode(), r.body());
    }

    @Test
    void subscriberApiValidationReturnsFhirOperationOutcome() throws Exception {
        HttpResponse<String> r = send(request("/api/subscriber/flag?code=289999999105", "redwood", "vhp_service,dev_test_api")
                .header("OdsCode", "111TESTORG").GET().build());

        assertEquals(400, r.statusCode(), r.body());
        assertTrue(r.body().contains("OperationOutcome"), r.body());
        assertTrue(r.body().contains("Missing subject parameter"), r.body());
    }

    @Test
    void staticDocsPageIsServed() throws Exception {
        HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(base + "/index.html")).GET().build());
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("/api/login/oauth/access_token"));
    }
}
