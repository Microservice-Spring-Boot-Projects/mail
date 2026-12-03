package ml.dev.mail.service;

import jakarta.mail.BodyPart;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.search.AndTerm;
import jakarta.mail.search.BodyTerm;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.FromStringTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.search.SearchTerm;
import jakarta.mail.search.SubjectTerm;
import ml.dev.common.dto.MediaDTO;
import ml.dev.common.dto.config.AccountDTO;
import ml.dev.common.dto.mail.MailDTO;
import ml.dev.common.dto.mail.MailSearchRequestDTO;
import ml.dev.common.exception.ExceptionCodes;
import ml.dev.common.exception.MLException;

import org.apache.commons.io.IOUtils;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import io.micrometer.common.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

@Service
public class EmailService {

    private static final Logger logger = Logger.getLogger(EmailService.class.getName());
    private final AccountService accountService;

    public EmailService(AccountService accountService) {
        this.accountService = accountService;
    }

    public List<MailDTO> getMails(MailSearchRequestDTO msr) throws MLException {
        Store store = getImapsConnection(msr.getAccountIdentifier());
        try {
            Folder inbox = store.getFolder("inbox");
            inbox.open(Folder.READ_ONLY);
            List<SearchTerm> lSearchTerms = new ArrayList<>();
            lSearchTerms.add(receivedDateTerm(msr.getReceivedOn()));
            if (msr.getFromSearchTerm() != null && !msr.getFromSearchTerm().isEmpty())
                lSearchTerms.add(new FromStringTerm(msr.getFromSearchTerm()));
            if (msr.getSubjectSearchTerm() != null && !msr.getSubjectSearchTerm().isEmpty())
                lSearchTerms.add(new SubjectTerm(msr.getSubjectSearchTerm()));
            if (msr.getBodySearchTerm() != null && !msr.getBodySearchTerm().isEmpty())
                lSearchTerms.add(new BodyTerm(msr.getBodySearchTerm()));
            Message[] messages = inbox.search(new AndTerm(lSearchTerms.toArray(new SearchTerm[0])));
            return Arrays.asList(messages).stream().map(this::mapperDTO).toList();
        } catch (MessagingException e) {
            throw new MLException(ExceptionCodes.MAIL_SERVER_FAILED, e);
        }
    }

    /**
     * Without a day all mails received since today, otherwise exactly the mails of that day (IMAP compares
     * only the date, in the time zone of the server).
     */
    static ReceivedDateTerm receivedDateTerm(String receivedOn) throws MLException {
        if (receivedOn == null || receivedOn.isBlank()) {
            Date yesterday = Date.from(LocalDate.now().minusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant());
            return new ReceivedDateTerm(ComparisonTerm.GT, yesterday);
        }
        try {
            LocalDate day = LocalDate.parse(receivedOn.trim());
            return new ReceivedDateTerm(ComparisonTerm.EQ,
                    Date.from(day.atStartOfDay(ZoneId.systemDefault()).toInstant()));
        } catch (DateTimeParseException e) {
            throw new MLException(400, "Ungültiges Datum (erwartet yyyy-MM-dd): " + receivedOn);
        }
    }

    private MailDTO mapperDTO(Message message) {
        try {
            MailDTO mailDTO = new MailDTO();
            mailDTO.setSubject(message.getSubject());
            if (message.isMimeType("text/plain"))
                mailDTO.setText(message.getContent().toString());
            if (message.isMimeType("multipart/*")) {
                MimeMultipart mimeMultipart = (MimeMultipart) message.getContent();
                mailDTO.setText(getTextFromMimeMultipart(mimeMultipart));
            }
            mailDTO.setTos(Arrays.asList(message.getRecipients(Message.RecipientType.TO)).stream()
                    .map(Object::toString)
                    .toList());
            if (message.getRecipients(Message.RecipientType.CC) != null)
                mailDTO.setCcs(Arrays.asList(message.getRecipients(Message.RecipientType.CC)).stream()
                        .map(Object::toString).toList());

            mailDTO.setFrom(((InternetAddress) message.getFrom()[0]).getAddress());
            mailDTO.setMedias(getAttachmentFiles(message));
            return mailDTO;
        } catch (MessagingException | IOException e) {
            logger.log(Level.SEVERE, e.getMessage());
            return null;
        }
    }

    private Store getImapsConnection(String identifier) throws MLException {
        AccountDTO accountDTO = accountService.getAccountData("mail", identifier);
        Properties props = System.getProperties();
        props.setProperty("mail.store.protocol", "imaps");
        Session session = Session.getDefaultInstance(props, null);
        try {
            Store store = session.getStore("imaps");
            store.connect(accountDTO.getProperty("mail.imap.host", "mail").getPropertyValue(),
                    accountDTO.getProperty("mail.sender.username", "mail").getPropertyValue(),
                    accountDTO.getProperty("mail.sender.password", "mail").getPropertyValue());
            return store;
        } catch (MessagingException e) {
            logger.log(Level.SEVERE, e.getMessage());
            throw new MLException(ExceptionCodes.MAIL_SERVER_FAILED, e);
        }
    }

    public void sendMail(MailDTO mailDTO, String accountId) {
        JavaMailSender jms = getJavaMailSender(accountId);
        MimeMessage message = jms.createMimeMessage();
        try {
            MimeMessageHelper helperMsg = new MimeMessageHelper(message, true);
            helperMsg.setFrom(mailDTO.getFrom());
            if (mailDTO.getReplyTo() != null)
                helperMsg.setReplyTo(mailDTO.getReplyTo());
            mailDTO.getTos().forEach(
                    to -> {
                        try {
                            helperMsg.addTo(to);
                        } catch (MessagingException e) {
                            throw new RuntimeException(e);
                        }
                    });
            if (mailDTO.getBccs() != null && !mailDTO.getBccs().isEmpty())
                mailDTO.getBccs().forEach(
                        bcc -> {
                            try {
                                helperMsg.addBcc(bcc);
                            } catch (MessagingException e) {
                                throw new RuntimeException(e);
                            }
                        });
            if (mailDTO.getCcs() != null && !mailDTO.getCcs().isEmpty())
                mailDTO.getCcs().forEach(
                        cc -> {
                            try {
                                helperMsg.addCc(cc);
                            } catch (MessagingException e) {
                                throw new RuntimeException(e);
                            }
                        });
            helperMsg.setSubject(mailDTO.getSubject());
            helperMsg.setText(mailDTO.getText(), true);
            if (!mailDTO.getMedias().isEmpty())
                for (MediaDTO mediaDTO : mailDTO.getMedias()) {
                    ByteArrayResource resource = new ByteArrayResource(mediaDTO.getContent());
                    // media referenced as <img src="cid:name"> in the html text is embedded instead
                    // of attached
                    if (mailDTO.getText() != null && mailDTO.getText().contains("cid:" + mediaDTO.getName()))
                        helperMsg.addInline(mediaDTO.getName(), resource, mediaDTO.getContentType());
                    else
                        helperMsg.addAttachment(mediaDTO.getName(), resource);
                }
            jms.send(message);
        } catch (MessagingException e) {
            logger.log(Level.SEVERE, e.getMessage());
        }
    }

    public JavaMailSender getJavaMailSender(String accountId) {
        logger.log(Level.INFO, "Fetching JavaMailSender for account: {" + accountId + "}", accountId);
        AccountDTO accountDTO = accountService.getAccountData("mail", accountId);
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(accountDTO.getProperty("mail.sender.host", "mail").getPropertyValue());
        mailSender.setPort(Integer.valueOf(accountDTO.getProperty("mail.sender.port", "mail").getPropertyValue()));

        mailSender.setUsername(accountDTO.getProperty("mail.sender.username", "mail").getPropertyValue());
        mailSender.setPassword(accountDTO.getProperty("mail.sender.password", "mail").getPropertyValue());

        Properties props = mailSender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.socketFactory.class", "javax.net.ssl.SSLSocketFactory");
        props.put("mail.smtp.socketFactory.fallback", "false");
        props.put("mail.imap.ssl.trust", "*");
        props.put("mail.smtp.ssl.trust", "*");
        props.put("mail.smtp.ssl.checkserveridentity", "false");
        props.put("debug", "true");
        return mailSender;
    }

    private String getTextFromMimeMultipart(
            MimeMultipart mimeMultipart) throws MessagingException, IOException {
        String result = "";
        for (int i = 0; i < mimeMultipart.getCount(); i++) {
            BodyPart bodyPart = mimeMultipart.getBodyPart(i);
            if (bodyPart.isMimeType("text/plain")) {
                return result + "\n" + bodyPart.getContent(); // without return, same text appears twice in my tests
            }
            result += this.parseBodyPart(bodyPart);
        }
        return result;
    }

    private String parseBodyPart(BodyPart bodyPart) throws MessagingException, IOException {
        if (bodyPart.isMimeType("text/html"))
            return "\n" + org.jsoup.Jsoup
                    .parse(bodyPart.getContent().toString())
                    .text();
        if (bodyPart.getContent() instanceof MimeMultipart mimeMultipart)
            return getTextFromMimeMultipart(mimeMultipart);
        return "";
    }

    private List<MediaDTO> getAttachmentFiles(Message msg) {
        List<MediaDTO> attachments = new ArrayList<>();
        try {
            collectAttachments(msg, attachments, true);
        } catch (MessagingException | IOException e) {
            logger.log(Level.SEVERE, e.getMessage());
        }
        return attachments;
    }

    /**
     * Collects the attachments of all levels: PDFs are often nested (multipart/mixed -> multipart/related ->
     * application/pdf) or the mail consists of the PDF only. Forwarded mails (message/rfc822) are searched too.
     */
    static void collectAttachments(Part part, List<MediaDTO> attachments, boolean root)
            throws MessagingException, IOException {
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++)
                collectAttachments(multipart.getBodyPart(i), attachments, false);
            return;
        }
        if (part.isMimeType("message/rfc822") && part.getContent() instanceof Part nested) {
            collectAttachments(nested, attachments, false);
            return;
        }
        boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())
                || StringUtils.isNotBlank(part.getFileName());
        boolean pdf = part.isMimeType("application/pdf");
        // the text of the mail itself is no attachment
        if (!attachment && !pdf || root && !pdf)
            return;
        String name = StringUtils.isNotBlank(part.getFileName()) ? part.getFileName() : "attachment.pdf";
        try (InputStream is = part.getInputStream()) {
            attachments.add(new MediaDTO(part.getContentType(), IOUtils.toByteArray(is), name));
        }
    }

}