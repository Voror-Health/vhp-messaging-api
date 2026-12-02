package org.endeavourhealth.messagingapi.endpoints;

import com.amazonaws.ClientConfiguration;
import com.amazonaws.SdkBaseException;
import com.amazonaws.auth.DefaultAWSCredentialsProviderChain;
import com.amazonaws.regions.Regions;
import com.amazonaws.retry.PredefinedRetryPolicies;
import com.amazonaws.services.s3.AmazonS3ClientBuilder;
import com.amazonaws.services.s3.model.ObjectMetadata;
import com.amazonaws.services.s3.transfer.Transfer;
import com.amazonaws.services.s3.transfer.TransferManager;
import com.amazonaws.services.s3.transfer.TransferManagerBuilder;
import com.amazonaws.services.s3.transfer.Upload;
import com.codahale.metrics.annotation.Timed;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.http.entity.ContentType;
import org.endeavourhealth.common.config.ConfigManager;
import org.endeavourhealth.common.utility.MetricsHelper;
import org.endeavourhealth.core.database.dal.usermanager.caching.OrganisationCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

@Path("/")
public class PostFileEndpoint {
	private static final Logger LOG = LoggerFactory.getLogger(PostFileEndpoint.class);

	@POST
	@Path("/PostFile")
	@RolesAllowed({"dds_messaging_post_file"})
	@Timed(absolute = true, name="PostFileEndpoint.PostFile")
	@Consumes(MediaType.MULTIPART_FORM_DATA)
	public Response uploadFiles(@Context final HttpServletRequest request,
								@QueryParam("organisationId") String organisationId) {
		MetricsHelper.recordEvent("post-file");

		if (organisationId == null || organisationId.isBlank()) {
			return Response.status(Response.Status.BAD_REQUEST).entity("organisationId query parameter is required").build();
		}

		// Check that we have a multi-part file upload request
		if (isMultipartContent(request)) {
			// Multipart parsing is done by the container (see <multipart-config> in web.xml). Parts larger than
			// the configured threshold are spooled to a temp file and removed by part.delete() below,
			// which replaces commons-fileupload's DiskFileItemFactory + FileCleaningTracker.
			List<Part> fileParts = new ArrayList<>();
			try {
				// Parse and upload the files
				Collection<Part> parts = request.getParts();
				for (Part part : parts) {
					if (part.getSubmittedFileName() != null) {   // i.e. !FileItem.isFormField()
						fileParts.add(part);
					}
				}

				// Check the publisher has a DPA with Discovery before moving the data onto AWS
				if (publisherHasDPA(organisationId)) {
					moveDataFilesToAWS(organisationId, fileParts);
				}
				else {
					return Response.serverError().status(Response.Status.METHOD_NOT_ALLOWED).entity(String.format("No DPA for publishing organisation: %s",organisationId)).build();
				}
			} catch (Exception e) {
				return Response.serverError().status(Response.Status.PRECONDITION_FAILED).entity(e.getMessage()).build();
			} finally {
				deleteTempFiles(fileParts);
			}
			return Response.ok().status(Response.Status.OK).entity("Data file upload complete").build();
		}
		return Response.serverError().status(Response.Status.METHOD_NOT_ALLOWED).entity("Unexpected content. Multi-part expected").build();
	}

	/** Same test as commons-fileupload's ServletFileUpload.isMultipartContent */
	private static boolean isMultipartContent(HttpServletRequest request) {
		String contentType = request.getContentType();
		return "POST".equalsIgnoreCase(request.getMethod())
				&& contentType != null
				&& contentType.toLowerCase(Locale.ENGLISH).startsWith("multipart/");
	}

	private static void deleteTempFiles(List<Part> parts) {
		for (Part part : parts) {
			try {
				part.delete();
			} catch (Exception ex) {
				LOG.warn("Failed to delete temporary upload file for {}", part.getSubmittedFileName(), ex);
			}
		}
	}

	private static void moveDataFilesToAWS(String organisationId, List<Part> fileParts) throws Exception {
		{
			JsonNode apiAWSConfig;
			try {
				apiAWSConfig = ConfigManager.getConfigurationAsJson("aws", "messaging-api");
			}
			catch (Exception ex)
			{
				throw new Exception("Failed to get messaging-api configuration for aws",ex);
			}

			String awsBucketName = apiAWSConfig.findValue("s3-bucket").textValue();
			String awsKeyPathPrefix = apiAWSConfig.findValue("keypath-prefix").textValue();

			ClientConfiguration clientConfig = new ClientConfiguration();
			clientConfig.setConnectionTimeout(7200000); clientConfig.setSocketTimeout(7200000); clientConfig.setRequestTimeout(7200000);
			clientConfig.setRetryPolicy(PredefinedRetryPolicies.getDefaultRetryPolicyWithCustomMaxRetries(5));

			AmazonS3ClientBuilder s3 = AmazonS3ClientBuilder.standard()
					.withClientConfiguration(clientConfig)
					.withCredentials(DefaultAWSCredentialsProviderChain.getInstance())   //default will use servers IAM implementation
					.withRegion(Regions.EU_WEST_2);

			// one TransferManager for all files in the request (the original built a new one per file and
			// then shut down yet another new one, leaking the ones that did the uploads)
			TransferManager tx = TransferManagerBuilder.standard().withS3Client(s3.build()).build();
			try {
				for (Part filePart: fileParts) {
					// get the file stream from the temp file on disk
					try (InputStream uploadedInputStream = filePart.getInputStream()) {
						ObjectMetadata metaData = new ObjectMetadata();
						metaData.setContentType(ContentType.APPLICATION_OCTET_STREAM.getMimeType());
						long sizeInBytes = filePart.getSize();
						metaData.setContentLength(sizeInBytes);

						// create the AWS object key from the inbound filename
						String keyPath = createFileKey(awsKeyPathPrefix, organisationId, filePart.getSubmittedFileName());
						LOG.info("keyPath: " + keyPath + " available to upload. Received bytes: " + sizeInBytes);

						// upload the file stream to AWS
						Upload upload = tx.upload(awsBucketName, keyPath, uploadedInputStream, metaData);
						upload.waitForCompletion();

						if (upload.getState() == Transfer.TransferState.Canceled)
						{
							LOG.warn("Upload cancelled");
							throw new SdkBaseException("Upload cancelled");
						}

						LOG.info("File: " + keyPath + " received and uploaded to AWS bucket: " + awsBucketName);
					}
				}
			} finally {
				tx.shutdownNow();
			}
		}
	}


	private static String createFileKey(String keyPathPrefix, String organisationId, String filePath) {
		// will create something like sftp01/sftp/YGM24/<folder>/<filename>
		return keyPathPrefix.concat("/"+organisationId+"/").concat(filePath.replace("\\", "/"));
	}

	private static boolean publisherHasDPA(String organisationId)  {
		// check DPA in place for data publishing org
		// may be a parent_child orgId, so check parent only, i.e. YDDH3_09A
		String [] parts = organisationId.split("_");
		if (parts.length > 1) {
			organisationId = parts [0];
		}
		try {
			// answered by the vhp-datasteward API (see the OrganisationCache override in this webapp)
			return OrganisationCache.doesOrganisationHaveDPA(organisationId);

		} catch (Exception ex) {
			LOG.error("Exception in publisherHasDPA for organisationId ("+organisationId+")", ex);
			return false;
		}
	}
}
