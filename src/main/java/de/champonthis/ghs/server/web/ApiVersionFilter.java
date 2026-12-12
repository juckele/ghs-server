package de.champonthis.ghs.server.web;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import de.champonthis.ghs.server.businesslogic.ApiVersion;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * States the API version and the minimum client API version on every
 * response, set first so errors of all later filters carry them too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiVersionFilter extends OncePerRequestFilter {

	private final String minApiVersion;

	public ApiVersionFilter(ApiVersion apiVersion) {
		this.minApiVersion = apiVersion.getMinApiVersion();
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		response.setHeader(ApiVersion.HEADER, ApiVersion.API_VERSION);
		response.setHeader(ApiVersion.MIN_HEADER, minApiVersion);
		filterChain.doFilter(request, response);
	}

}
