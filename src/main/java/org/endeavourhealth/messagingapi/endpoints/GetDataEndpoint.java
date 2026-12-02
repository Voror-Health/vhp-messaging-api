package org.endeavourhealth.messagingapi.endpoints;

import com.codahale.metrics.annotation.Timed;
import org.endeavourhealth.common.utility.MetricsHelper;
import org.endeavourhealth.core.configuration.ConfigWrapper;
import org.endeavourhealth.core.configuration.Pipeline;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/")
public class GetDataEndpoint {
	@GET
	@Produces(MediaType.APPLICATION_JSON)
	@Path("/GetData")
	@Timed(absolute = true, name="GetDataEndpoint.GetData")
	@RolesAllowed({"vhp_messaging_get"})
	public Response getData(@Context HttpHeaders headers) {
		MetricsHelper.recordEvent("get-data");

		Pipeline pipeline = ConfigWrapper.getInstance().getGetData().getPipeline();
		//super-class process function is for posting data, so commenting this out until properly implemented
		return null;
		//return process(headers, null, pipeline);
	}

}
