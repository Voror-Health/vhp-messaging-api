package org.endeavourhealth.messagingapi.framework;

import com.codahale.metrics.MetricRegistry;
import io.dropwizard.metrics.jersey31.InstrumentedResourceMethodApplicationListener;
import org.endeavourhealth.common.utility.MetricsHelper;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.filter.RolesAllowedDynamicFeature;

/**
 * Jakarta port of {@code org.endeavourhealth.coreui.framework.JerseyApplication}.
 *
 * <p>Registers the MetricRegistry so the {@code @Timed} annotations on the endpoints are recorded (same as
 * the original), plus the providers the original listed in web.xml:</p>
 * <ul>
 *     <li>{@link JacksonFeature} - JSON support</li>
 *     <li>{@link RolesAllowedDynamicFeature} - enforces {@code @RolesAllowed}/{@code @PermitAll}. This
 *     replaces the Keycloak-specific {@code CustomRolesAllowedFeature}; roles now come from the Casdoor
 *     token via {@code SecurityContext.isUserInRole}.</li>
 * </ul>
 */
public class JerseyApplication extends ResourceConfig {

    public JerseyApplication() {
        packages("org.endeavourhealth.messagingapi.endpoints");

        register(JacksonFeature.class);
        register(RolesAllowedDynamicFeature.class);

        //simply register the MetricsRegistry (which is already configured to connect to Graphite) with the app
        MetricRegistry registry = MetricsHelper.getRegistry();
        register(new InstrumentedResourceMethodApplicationListener(registry));
    }
}
