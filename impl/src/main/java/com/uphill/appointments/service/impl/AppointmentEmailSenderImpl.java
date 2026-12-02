package com.uphill.appointments.service.impl;

import com.uphill.appointments.config.props.IntegrationProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.service.AppointmentEmailSender;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * Delivery is at-least-once; deterministic {@code X-Entity-Ref-ID} and {@code Message-ID}
 * headers based on {@code appointmentId} allow downstream MTAs or recipients to deduplicate retries.
 */
@Service
public class AppointmentEmailSenderImpl implements AppointmentEmailSender {

    private static final DateTimeFormatter LOCAL_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX");

    private final JavaMailSender mailSender;
    private final String fromAddress;
    private final ZoneId clinicZone;

    public AppointmentEmailSenderImpl(JavaMailSender mailSender, IntegrationProperties properties) {

        this.mailSender = mailSender;
        this.fromAddress = properties.getEmailFrom();
        this.clinicZone = ZoneId.of(properties.getClinicZoneId());
    }

    @Override
    public void sendConfirmation(AppointmentDetailsDTO appointment) {

        ZonedDateTime localStart = appointment.getStartsAt().atZoneSameInstant(clinicZone);
        ZonedDateTime localEnd = appointment.getEndsAt().atZoneSameInstant(clinicZone);

        MimeMessage message = mailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(fromAddress);
            helper.setTo(appointment.getPatientEmail());
            helper.setSubject("Medical Appointment Confirmation - " + appointment.getSpecialtyName());
            helper.setText(buildBody(appointment, localStart, localEnd), false);
            message.setHeader("X-Entity-Ref-ID", appointment.getAppointmentId().toString());
            message.setHeader("Message-ID", "<appointment-" + appointment.getAppointmentId() + "@uphill.pt>");
        } catch (MessagingException ex) {
            throw new MailPreparationException("Failed to prepare confirmation email", ex);
        }

        mailSender.send(message);
    }

    private String buildBody(
            AppointmentDetailsDTO appointment,
            ZonedDateTime localStart,
            ZonedDateTime localEnd
    ) {

        return """
                Hello %s,

                Your medical appointment has been confirmed.

                Appointment ID: %s
                Specialty: %s
                Doctor: %s
                Room: %s
                Start (%s): %s
                End (%s): %s

                Regards,
                Uphill Healthcare
                """.formatted(
                appointment.getPatientName(),
                appointment.getAppointmentId(),
                appointment.getSpecialtyName(),
                appointment.getDoctorName(),
                appointment.getRoomCode(),
                clinicZone.getId(),
                LOCAL_TIME_FORMATTER.format(localStart),
                clinicZone.getId(),
                LOCAL_TIME_FORMATTER.format(localEnd)
        );
    }
}
