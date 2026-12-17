package com.example.backend.users;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class InvitationEmailService {

    private static final Logger log = LoggerFactory.getLogger(InvitationEmailService.class);
    private static final DateTimeFormatter EXPIRY_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");

    private final JavaMailSender mailSender;
    private final String fromAddress;

    public InvitationEmailService(
            JavaMailSender mailSender,
            @Value("${app.mail.from:no-reply@yourportal.local}") String fromAddress) {
        this.mailSender = mailSender;
        this.fromAddress = fromAddress;
    }

    public boolean sendInvitationEmail(
            String toEmail,
            String roleCode,
            String inviteLink,
            OffsetDateTime expiresAt) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(toEmail);
            message.setSubject("You're invited to the Secure File Sharing Portal");

            String expiryText = expiresAt != null ? EXPIRY_FMT.format(expiresAt) : "soon";
            message.setText(
                "Hello,\n\n"
                + "You have been invited to join the Secure File Sharing Portal with the role: "
                + roleCode + ".\n\n"
                + "Accept your invitation using the link below:\n"
                + inviteLink + "\n\n"
                + "This invitation link expires on " + expiryText + ".\n\n"
                + "If you were not expecting this invitation, you can safely ignore this email."
            );

            mailSender.send(message);
            return true;
        } catch (Exception ex) {
            log.error("Failed to send invitation email to {}: {}", toEmail, ex.getMessage());
            return false;
        }
    }
}