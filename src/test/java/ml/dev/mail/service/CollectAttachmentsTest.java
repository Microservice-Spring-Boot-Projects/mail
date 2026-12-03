package ml.dev.mail.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import jakarta.activation.DataHandler;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import ml.dev.common.dto.MediaDTO;

class CollectAttachmentsTest {

    private static final byte[] PDF = "%PDF-1.4 test".getBytes();

    private static final Session SESSION = Session.getInstance(new Properties());

    private static MimeBodyPart text(String subtype, String text) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setText(text, "UTF-8", subtype);
        return part;
    }

    private static MimeBodyPart file(String contentType, String fileName, String disposition) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(PDF, contentType)));
        if (fileName != null)
            part.setFileName(fileName);
        part.setDisposition(disposition);
        return part;
    }

    private static MimeMultipart multipart(String subtype, MimeBodyPart... parts) throws Exception {
        MimeMultipart multipart = new MimeMultipart(subtype);
        for (MimeBodyPart part : parts)
            multipart.addBodyPart(part);
        return multipart;
    }

    private static MimeBodyPart wrap(MimeMultipart multipart) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setContent(multipart);
        return part;
    }

    /** Writes and parses the message again, like it comes from the IMAP server. */
    private static List<MediaDTO> collect(MimeMessage message) throws Exception {
        message.saveChanges();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        message.writeTo(out);
        MimeMessage parsed = new MimeMessage(SESSION, new java.io.ByteArrayInputStream(out.toByteArray()));
        List<MediaDTO> attachments = new ArrayList<>();
        EmailService.collectAttachments(parsed, attachments, true);
        return attachments;
    }

    private static MimeMessage message(MimeMultipart content) throws Exception {
        MimeMessage message = new MimeMessage(SESSION);
        message.setContent(content);
        return message;
    }

    @Test
    void findsTopLevelAttachment() throws Exception {
        List<MediaDTO> attachments = collect(message(multipart("mixed", text("plain", "Hallo"),
                file("application/pdf", "rechnung.pdf", Part.ATTACHMENT))));
        assertThat(attachments).extracting(MediaDTO::getName).containsExactly("rechnung.pdf");
        assertThat(attachments.getFirst().getContent()).isEqualTo(PDF);
    }

    @Test
    void findsNestedPdf() throws Exception {
        // mixed -> related (html + logo) and the pdf inside another nested mixed
        MimeMultipart related = multipart("related", text("html", "<p>Rechnung</p>"),
                file("image/png", "logo.png", Part.INLINE));
        MimeMultipart inner = multipart("mixed", wrap(related),
                file("application/pdf", "rechnung.pdf", Part.ATTACHMENT));
        List<MediaDTO> attachments = collect(message(multipart("mixed", wrap(inner))));
        assertThat(attachments).extracting(MediaDTO::getName).containsExactly("logo.png", "rechnung.pdf");
    }

    @Test
    void findsPdfWithoutFileNameOrDisposition() throws Exception {
        List<MediaDTO> attachments = collect(message(multipart("mixed", text("plain", "Hallo"),
                file("application/pdf", null, null))));
        assertThat(attachments).extracting(MediaDTO::getName).containsExactly("attachment.pdf");
    }

    @Test
    void mailConsistingOfPdfOnly() throws Exception {
        MimeMessage message = new MimeMessage(SESSION);
        message.setDataHandler(new DataHandler(new ByteArrayDataSource(PDF, "application/pdf")));
        message.setFileName("rechnung.pdf");
        assertThat(collect(message)).extracting(MediaDTO::getName).containsExactly("rechnung.pdf");
    }

    @Test
    void plainTextMailHasNoAttachments() throws Exception {
        MimeMessage message = new MimeMessage(SESSION);
        message.setText("Hallo");
        assertThat(collect(message)).isEmpty();
    }

}
