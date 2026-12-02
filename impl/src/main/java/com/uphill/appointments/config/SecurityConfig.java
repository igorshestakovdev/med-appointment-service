package com.uphill.appointments.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.uphill.appointments.api.dto.error.ApiErrorResponse;
import com.uphill.appointments.config.props.SecurityProperties;
import com.uphill.appointments.dto.UserRole;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ObjectMapper objectMapper,
            Clock clock
    ) throws Exception {

        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/prometheus").hasRole(UserRole.ADMIN.name())
                        .requestMatchers(HttpMethod.POST, "/appointments").hasRole(UserRole.USER.name())
                        .requestMatchers(HttpMethod.GET, "/appointments").hasRole(UserRole.ADMIN.name())
                        .requestMatchers("/delivery-tasks/**").hasRole(UserRole.ADMIN.name())
                        .anyRequest().authenticated()
                )
                .httpBasic(basic -> basic.authenticationEntryPoint((request, response, authException) ->
                        writeError(response, objectMapper, clock, HttpStatus.UNAUTHORIZED,
                                "UNAUTHORIZED", "Authentication credentials are missing or invalid")))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                writeError(response, objectMapper, clock, HttpStatus.UNAUTHORIZED,
                                        "UNAUTHORIZED", "Authentication credentials are missing or invalid"))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeError(response, objectMapper, clock, HttpStatus.FORBIDDEN,
                                        "FORBIDDEN", "Insufficient permissions to access this resource"))
                )
                .build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {

        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(SecurityProperties properties, PasswordEncoder encoder) {

        UserDetails user = User.builder()
                .username(properties.getUserUsername())
                .password(encoder.encode(properties.getUserPassword()))
                .roles(UserRole.USER.name())
                .build();

        UserDetails admin = User.builder()
                .username(properties.getAdminUsername())
                .password(encoder.encode(properties.getAdminPassword()))
                .roles(UserRole.ADMIN.name())
                .build();

        return new InMemoryUserDetailsManager(user, admin);
    }

    private void writeError(
            HttpServletResponse response,
            ObjectMapper objectMapper,
            Clock clock,
            HttpStatus status,
            String code,
            String detail
    ) throws IOException {

        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        ApiErrorResponse body = new ApiErrorResponse(
                code,
                detail,
                MDC.get("requestId"),
                OffsetDateTime.now(clock)
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
