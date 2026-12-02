package org.endeavourhealth.messagingapi.endpoints;

import com.codahale.metrics.annotation.Timed;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.http.HttpStatus;
import org.endeavourhealth.common.utility.MetricsHelper;
import org.endeavourhealth.core.configuration.ConfigWrapper;
import org.endeavourhealth.core.configuration.Pipeline;
import org.endeavourhealth.core.database.dal.DalProvider;
import org.endeavourhealth.core.database.dal.audit.ExchangeGeneralErrorDalI;
import org.endeavourhealth.core.database.dal.audit.models.Exchange;
import org.endeavourhealth.core.database.dal.audit.models.HeaderKeys;
import org.endeavourhealth.core.database.dal.usermanager.caching.OrganisationCache;
import org.endeavourhealth.core.messaging.pipeline.PipelineProcessor;
import org.endeavourhealth.transform.common.AuditWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.util.Date;
import java.util.HashMap;
import java.util.UUID;

@Path("/")
public class PostMessageEndpoint {
    private static final Logger LOG = LoggerFactory.getLogger(PostMessageEndpoint.class);

    private static final ExchangeGeneralErrorDalI errorDal = DalProvider.factoryExchangeGeneralErrorDal();

    static final String POST_MESSAGE_RETIRED = "PostMessage has been retired and no longer accepts messages."
            + " Nothing was stored or processed. Post to PostMessageAsync instead.";

    /**
     * VHP: retired. Its pipeline did not open the envelope, check for a DPA or validate the sender (those are
     * steps of the PostMessageAsync pipeline), so it was a way to get a message accepted without those checks.
     * The path and role are kept so existing callers get a clear answer (HTTP 410 Gone) rather than a 404.
     * Any content type is accepted so that every caller sees this message, not a 415.
     * The request body is not read into an exchange, nothing is written to the database and no pipeline runs.
     */
    @POST
    @Produces(MediaType.APPLICATION_JSON)
    @Timed(absolute = true, name="PostMessageEndpoint.PostMessage")
    @Path("/PostMessage")
    @RolesAllowed({"vhp_messaging_post"})
    public Response postMessage(@Context SecurityContext sc) throws Exception {
        MetricsHelper.recordEvent("post-message-retired");

        String caller = sc != null && sc.getUserPrincipal() != null ? sc.getUserPrincipal().getName() : "unknown";
        LOG.warn("Rejected a call to the retired PostMessage endpoint from {}", caller);

        ObjectNode obj = new ObjectNode(new ObjectMapper().getNodeFactory());
        obj.put("error", "endpoint_retired");
        obj.put("message", POST_MESSAGE_RETIRED);
        obj.put("use", "PostMessageAsync");

        return Response
                .status(Response.Status.GONE)
                .entity(new ObjectMapper().writeValueAsString(obj))
                .build();
    }

    @POST
    // @Consumes(MediaType.APPLICATION_JSON)
    // @Produces(MediaType.APPLICATION_JSON)
    @Path("/PostMessageAsync")
    @Timed(absolute = true, name="PostMessageEndpoint.PostMessageAsync")
    @RolesAllowed({"vhp_messaging_post"})
    public Response postMessageAsync(@Context HttpHeaders headers, String body) throws Throwable {
        MetricsHelper.recordEvent("post-message-async");

        UUID exchangeId = UUID.randomUUID();

        Pipeline pipeline = ConfigWrapper.getInstance().getPostMessageAsync().getPipeline();

        Response response = null;
        try {
            response = process(headers, body, pipeline, exchangeId);

            if (response.getStatus() != HttpStatus.SC_OK
                    && response.getStatus() != HttpStatus.SC_ACCEPTED) {

                errorDal.save(exchangeId, response.getEntity().toString());
            }
        } catch (Throwable throwable) {
            // save the error message in the DB
            errorDal.save(exchangeId, throwable.getMessage());
            throw throwable;
        }

        return response;
    }


    /**
     * Copies the HTTP request headers into the exchange headers (a case-sensitive map).
     * VHP port: the Content-Type header is stored under HeaderKeys.ContentType ("content-type") whatever case the
     * caller used. On Tomcat 11 the header arrives as "Content-Type" (as the SFTP Reader sends it), so OpenEnvelope
     * found no content type, ParserPool fell back to the JSON parser and the XML envelope failed with a Gson
     * MalformedJsonException.
     */
    static void copyRequestHeaders(HttpHeaders headers, Exchange exchange) {
        for (String key : headers.getRequestHeaders().keySet()) {
            //skip the authorization header, since that's comparatively huge and there's no need to carry it through RabbbitMQ
            if (key.equalsIgnoreCase("authorization")) {
                continue;
            }
            String value = headers.getHeaderString(key);
            if (key.equalsIgnoreCase(HeaderKeys.ContentType)) {
                key = HeaderKeys.ContentType;
            }
            exchange.setHeader(key, value);
        }
    }

    private Response process(HttpHeaders headers, String body, Pipeline pipeline, UUID exchangeId) throws Exception {

        Exchange exchange = new Exchange();
        exchange.setId(exchangeId);
        exchange.setBody(body);
        exchange.setTimestamp(new Date());
        exchange.setHeaders(new HashMap<>());

        //until we pass all validation, this exchange should not be allowed to be queued
        exchange.setHeaderAsBoolean(HeaderKeys.AllowQueueing, Boolean.FALSE);

        copyRequestHeaders(headers, exchange);

        //commit what we've just received to the DB
        try {
            AuditWriter.writeExchange(exchange);
        } catch (Exception ex) {
            throw new RuntimeException("Failed to write exchange to database", ex);
        }

        PipelineProcessor processor = new PipelineProcessor(pipeline);
        if (processor.execute(exchange)) {

            return Response
                    .ok()
                    .entity(exchangeId.toString())
                    .build();

        } else {

            return Response
                    .status(HttpStatus.SC_INTERNAL_SERVER_ERROR)
                    .entity(exchange.getException().getMessage())
                    .build();
        }
    }

    /**
     * SD-184
     * Adding an API call to allow the SFTP Reader to check if a DPA exists for a publisher so we don't
     * need to mess about with security groups and allow that server access to another DB
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    @Timed(absolute = true, name = "PostMessageEndpoint.hasDpa")
    @Path("/hasDpa")
    public Response hasDpa(@Context SecurityContext sc, @QueryParam("odsCode") String odsCode) throws Exception {

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode obj = new ObjectNode(mapper.getNodeFactory());

        boolean b = OrganisationCache.doesOrganisationHaveDPA(odsCode);
        obj.put("hasDPA", b);
        String retJson = mapper.writeValueAsString(obj);

        return Response
                .ok()
                .entity(retJson)
                .build();
    }
}
