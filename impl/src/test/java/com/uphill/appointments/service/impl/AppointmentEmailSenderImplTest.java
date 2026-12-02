package com.uphill.appointments.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.uphill.appointments.config.props.IntegrationProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;

@ExtendWith(MockitoExtension.class)
class AppointmentEmailSenderImplTest {

    @Mock
    private JavaMailSender mailSender;

    @Test
    void formatsConfirmationEmailInEuropeLisbonWithOffset() throws Exception {

        IntegrationProperties properties = new IntegrationProperties(
                "http://localhost:8081",
                "http://localhost:8082",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                "appointments@uphill.pt",
                "Europe/Lisbon"
        );
        AppointmentEmailSenderImpl sender = new AppointmentEmailSenderImpl(mailSender, properties);

        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);

        UUID appointmentId = UUID.randomUUID();
        AppointmentDetailsDTO details = new AppointmentDetailsDTO(
                appointmentId,
                "patient-demo",
                "Maria Silva",
                "maria@example.pt",
                OffsetDateTime.parse("2026-07-15T10:00:00Z"),
                OffsetDateTime.parse("2026-07-15T10:30:00Z"),
                "CARDIOLOGY",
                "Cardiology",
                3L,
                "Dr. Beatriz Ferreira",
                3L,
                "ROOM-201"
        );

        sender.sendConfirmation(details);

        verify(mailSender).send(mimeMessage);
        assertThat(mimeMessage.getAllRecipients()[0].toString()).isEqualTo("maria@example.pt");
        assertThat(mimeMessage.getHeader("X-Entity-Ref-ID", null)).isEqualTo(appointmentId.toString());
        assertThat(mimeMessage.getHeader("Message-ID", null))
                .isEqualTo("<appointment-" + appointmentId + "@uphill.pt>");
        assertThat(mimeMessage.getContent().toString())
                .contains("Dr. Beatriz Ferreira")
                .contains("ROOM-201")
                .contains("2026-07-15 11:00 +01:00")
                .contains("2026-07-15 11:30 +01:00");
    }

    @Test
    void wrapsMessagingExceptionIntoMailPreparationException() throws Exception {

        IntegrationProperties properties = new IntegrationProperties(
                "http://localhost:8081",
                "http://localhost:8082",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                "appointments@uphill.pt",
                "Europe/Lisbon"
        );
        AppointmentEmailSenderImpl sender = new AppointmentEmailSenderImpl(mailSender, properties);

        MimeMessage brokenMessage = mock(MimeMessage.class);
        when(mailSender.createMimeMessage()).thenReturn(brokenMessage);
        doThrow(new MessagingException("broken header")).when(brokenMessage).setHeader(anyString(), anyString());

        AppointmentDetailsDTO details = new AppointmentDetailsDTO(
                UUID.randomUUID(),
                "patient-demo",
                "Maria Silva",
                "maria@example.pt",
                OffsetDateTime.parse("2026-07-15T10:00:00Z"),
                OffsetDateTime.parse("2026-07-15T10:30:00Z"),
                "CARDIOLOGY",
                "Cardiology",
                3L,
                "Dr. Beatriz Ferreira",
                3L,
                "ROOM-201"
        );

        assertThatThrownBy(() -> sender.sendConfirmation(details))
                .isInstanceOf(MailPreparationException.class)
                .hasMessageContaining("Failed to prepare confirmation email");
    }
}
