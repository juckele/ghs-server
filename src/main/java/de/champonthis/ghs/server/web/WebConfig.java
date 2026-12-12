package de.champonthis.ghs.server.web;

import java.io.File;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import de.champonthis.ghs.server.businesslogic.ApiVersion;
import de.champonthis.ghs.server.util.GhsPaths;

@Configuration
@EnableWebMvc
public class WebConfig implements WebMvcConfigurer {

	private final ApiVersion apiVersion;

	public WebConfig(ApiVersion apiVersion) {
		this.apiVersion = apiVersion;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		// not for backups: their upload url works with any backup server and stores the payload unread
		registry.addInterceptor(new ApiVersionInterceptor(apiVersion)).addPathPatterns("/game", "/game/**");
	}

	@Override
	public void addResourceHandlers(ResourceHandlerRegistry registry) {
		registry.addResourceHandler("/noclient.html").addResourceLocations("classpath:/public/");

		registry.addResourceHandler("/**").addResourceLocations(
				"file:" + GhsPaths.clientFolder()
						.getAbsolutePath() + File.separator);
	}

}
