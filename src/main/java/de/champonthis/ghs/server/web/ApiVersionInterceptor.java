package de.champonthis.ghs.server.web;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.businesslogic.ApiVersion;
import de.champonthis.ghs.server.controller.ControllerResponseEntityExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Refuses REST requests of clients below the minimum API version with
 * {@code 426 Upgrade Required}. Runs after the CORS handling, so web clients
 * can read the refusal.
 */
public class ApiVersionInterceptor implements HandlerInterceptor {

	private final ApiVersion apiVersion;
	private final Gson gson = new Gson();

	public ApiVersionInterceptor(ApiVersion apiVersion) {
		this.apiVersion = apiVersion;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
			throws Exception {
		// preflight requests carry no custom headers
		if (CorsUtils.isPreFlightRequest(request)
				|| apiVersion.supported(ApiVersion.clientVersion(request.getHeader(ApiVersion.HEADER)))) {
			return true;
		}

		HttpStatus status = HttpStatus.UPGRADE_REQUIRED;
		JsonObject errorResponse = ControllerResponseEntityExceptionHandler.errorResponse(status, null);
		apiVersion.upgradeRequired().entrySet()
				.forEach(entry -> errorResponse.add(entry.getKey(), entry.getValue()));

		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write(gson.toJson(errorResponse));
		return false;
	}

}
