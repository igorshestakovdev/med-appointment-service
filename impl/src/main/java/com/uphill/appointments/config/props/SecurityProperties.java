package com.uphill.appointments.config.props;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Data
@Validated
@NoArgsConstructor
@AllArgsConstructor
@ConfigurationProperties(prefix = "app.security")
public class SecurityProperties {

    @NotBlank(message = "app.security.user-username must be configured")
    @Size(max = 128, message = "app.security.user-username must not exceed 128 characters")
    private String userUsername;
    @ToString.Exclude
    @NotBlank(message = "app.security.user-password must be configured")
    private String userPassword;
    @NotBlank(message = "app.security.admin-username must be configured")
    @Size(max = 128, message = "app.security.admin-username must not exceed 128 characters")
    private String adminUsername;
    @ToString.Exclude
    @NotBlank(message = "app.security.admin-password must be configured")
    private String adminPassword;
}
