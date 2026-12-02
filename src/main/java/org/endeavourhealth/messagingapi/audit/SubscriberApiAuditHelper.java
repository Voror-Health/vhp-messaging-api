package org.endeavourhealth.messagingapi.audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import org.endeavourhealth.core.database.dal.DalProvider;
import org.endeavourhealth.core.database.dal.audit.SubscriberApiAuditDalI;
import org.endeavourhealth.core.database.dal.audit.models.SubscriberApiAudit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;

/**
 * Jakarta port of {@code org.endeavourhealth.core.database.dal.audit.models.SubscriberApiAuditHelper}.
 * The library version takes javax servlet / JAX-RS types, which don't exist on Tomcat 11. The audit model
 * and DAL are the library ones, unchanged.
 */
public final class SubscriberApiAuditHelper {
    private static final Logger LOG = LoggerFactory.getLogger(SubscriberApiAuditHelper.class);

    private static final SubscriberApiAuditDalI apiAuditDal = DalProvider.factorySubscriberAuditApiDal();

    private SubscriberApiAuditHelper() {
    }

    public static void save(SubscriberApiAudit audit) {
        try {
            apiAuditDal.saveSubscriberApiAudit(audit);
        } catch (Exception ex) {
            LOG.error("Error saving audit", ex);
        }
    }

    public static void updateAudit(SubscriberApiAudit audit, Response response, boolean includeResponse) {
        int statusCode = response.getStatus();
        audit.setResponseCode(Integer.valueOf(statusCode));

        if (includeResponse && response.hasEntity()) {
            String json = (String) response.getEntity();
            audit.setResponseBody(json);
        }
    }

    public static void updateAuditAndSave(SubscriberApiAudit audit, Response response, boolean includeResponse) {
        updateAudit(audit, response, includeResponse);
        save(audit);
    }

    public static SubscriberApiAudit factory(UUID userUuid, HttpServletRequest request, UriInfo uriInfo) {

        SubscriberApiAudit audit = new SubscriberApiAudit();
        audit.setTimestmp(new Date());

        audit.setUserUuid(userUuid);

        String requestPath = uriInfo.getRequestUri().toString();
        audit.setRequestPath(requestPath);

        String requestAddress = request.getRemoteAddr();
        audit.setRemoteAddress(requestAddress);

        List<String> headerTokens = new ArrayList<>();
        Enumeration<String> headers = request.getHeaderNames();
        while (headers.hasMoreElements()) {
            String header = headers.nextElement();

            //ignore these two headers, as they don't give us anything useful
            if (header.equals("host")
                    || header.equals("authorization")) {
                continue;
            }
            String headerVal = request.getHeader(header);
            headerTokens.add(header + "=" + headerVal);
        }
        String headerStr = String.join(";", headerTokens);
        audit.setRequestHeaders(headerStr);

        return audit;
    }
}
