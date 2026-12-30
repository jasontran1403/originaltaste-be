package com.originaltaste.server.einvoice.service;

import com.originaltaste.server.entity.Order;
import com.originaltaste.server.entity.pos.PosOrder;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Gửi mail hoá đơn điện tử — đính kèm PDF.
 *
 * 2026-12-25:
 *   • Luôn BCC về {@link #defaultBcc} (mặc định lam.nguyen@original-taste.vn).
 *     Nếu địa chỉ BCC nằm trong danh sách TO người dùng nhập → loại khỏi TO
 *     (tránh gửi trùng).
 *   • Chuyển sang gửi ASYNC: endpoint controller trả về NGAY sau khi
 *     validate pre-check; quá trình fetch PDF từ Viettel + SMTP send
 *     chạy ở thread pool (@Async). Lỗi gửi mail CHỈ log — xử lý sau
 *     theo yêu cầu người dùng.
 *
 *   Pattern self-inject qua {@code @Lazy} để @Async qua proxy khi gọi
 *   method nội bộ cùng class (không thì Spring proxy bị bypass, @Async
 *   không có tác dụng).
 */
@Service
@Log4j2
public class InvoiceMailService {

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final ViettelEInvoiceService einvoiceService;
    /** Self-inject (lazy) để method @Async bên dưới được gọi qua proxy. */
    private final InvoiceMailService self;

    @Value("${spring.mail.username:}")
    private String fromAddress;

    @Value("${einvoice.mail.sender-name:Original Taste}")
    private String senderName;

    /** BCC mặc định cho mọi email hoá đơn. Rỗng = không BCC. */
    @Value("${einvoice.mail.default-bcc:lam.nguyen@original-taste.vn}")
    private String defaultBcc;

    public InvoiceMailService(ObjectProvider<JavaMailSender> mailSenderProvider,
                              ViettelEInvoiceService einvoiceService,
                              @Lazy InvoiceMailService self) {
        this.mailSenderProvider = mailSenderProvider;
        this.einvoiceService = einvoiceService;
        this.self = self;
    }

    // ═══════════════════════════════════════════════════════════════
    // Public API — validate sync, enqueue async
    // ═══════════════════════════════════════════════════════════════

    public boolean canSend(PosOrder order) {
        return order != null
                && order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()
                && order.getInvoiceTaxCode() != null && !order.getInvoiceTaxCode().isBlank();
    }

    public boolean canSend(Order order) {
        return order != null
                && order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()
                && order.getTaxCode() != null && !order.getTaxCode().isBlank();
    }

    /**
     * Lên lịch gửi hoá đơn POS. Validate pre-check synchronously
     * (throw RuntimeException nếu không hợp lệ để controller trả 400 ngay);
     * phần fetch PDF + SMTP chạy async.
     */
    public void sendIssuedInvoice(PosOrder order, String toEmail) {
        if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) {
            throw new RuntimeException("Đơn chưa phát hành hóa đơn, không thể gửi mail.");
        }
        boolean isBusiness = order.getInvoiceTaxCode() != null && !order.getInvoiceTaxCode().isBlank();
        if (!isBusiness) {
            throw new RuntimeException("Hóa đơn khách lẻ không hỗ trợ gửi mail.");
        }
        if (toEmail == null || toEmail.isBlank()) {
            throw new RuntimeException("Chưa nhập địa chỉ email nhận hóa đơn.");
        }
        if (mailSenderProvider.getIfAvailable() == null) {
            throw new RuntimeException("Chưa cấu hình gửi mail (SMTP). Vui lòng cấu hình spring.mail.* trước khi gửi.");
        }

        String[] recipients = parseAndFilterRecipients(toEmail);
        String bcc = normalizeBcc();
        if (recipients.length == 0 && (bcc == null || bcc.isEmpty())) {
            throw new RuntimeException("Địa chỉ email nhận không hợp lệ.");
        }

        // Enqueue — gọi qua `self` để @Async có hiệu lực.
        self.doSendPosInvoiceAsync(order, recipients, bcc);
    }

    /**
     * Lên lịch gửi hoá đơn đơn sỉ/lẻ (entity Order). Pre-check sync, send async.
     */
    public void sendIssuedInvoice(Order order, String toEmail) {
        if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) {
            throw new RuntimeException("Đơn chưa phát hành hóa đơn, không thể gửi mail.");
        }
        boolean isBusiness = order.getTaxCode() != null && !order.getTaxCode().isBlank();
        if (!isBusiness) {
            throw new RuntimeException("Hóa đơn khách lẻ không hỗ trợ gửi mail.");
        }
        if (toEmail == null || toEmail.isBlank()) {
            throw new RuntimeException("Chưa nhập địa chỉ email nhận hóa đơn.");
        }
        if (mailSenderProvider.getIfAvailable() == null) {
            throw new RuntimeException("Chưa cấu hình gửi mail (SMTP). Vui lòng cấu hình spring.mail.* trước khi gửi.");
        }

        String[] recipients = parseAndFilterRecipients(toEmail);
        String bcc = normalizeBcc();
        if (recipients.length == 0 && (bcc == null || bcc.isEmpty())) {
            throw new RuntimeException("Địa chỉ email nhận không hợp lệ.");
        }

        self.doSendSaleInvoiceAsync(order, recipients, bcc);
    }

    /**
     * 2026-12-29 — Gửi mail tự động SAU KHI phát hành hóa đơn (manual hoặc
     * auto từ queue). Khác {@link #sendIssuedInvoice(PosOrder, String)}:
     *   - Lấy email từ chính order.invoiceEmail (đã populate lúc khách khai
     *     báo). Null/blank → SKIP hoàn toàn, KHÔNG gửi, KHÔNG throw.
     *   - BCC mặc định vẫn đi về default-bcc như cũ. Nếu đơn khách lẻ (không
     *     có MST) → SKIP luôn vì HĐ khách lẻ không bắt buộc email.
     *   - SMTP chưa cấu hình → log warn, không throw.
     *   - Gửi ASYNC — không block flow phát hành.
     */
    public void sendIssuedInvoiceIfConfigured(PosOrder order) {
        if (order == null) return;
        if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) return;
        String taxCode = order.getInvoiceTaxCode();
        if (taxCode == null || taxCode.isBlank()) return;    // khách lẻ — bỏ qua
        String email = order.getInvoiceEmail();
        String bcc = normalizeBcc();
        // Không có email người nhận + không có BCC → không gửi.
        if ((email == null || email.isBlank()) && (bcc == null || bcc.isEmpty())) return;
        if (mailSenderProvider.getIfAvailable() == null) {
            log.warn("[InvoiceMail] SMTP chưa cấu hình — bỏ qua auto-send HĐ {}",
                    order.getEInvoiceNo());
            return;
        }
        String[] recipients = email != null ? parseAndFilterRecipients(email) : new String[0];
        if (recipients.length == 0 && (bcc == null || bcc.isEmpty())) return;
        self.doSendPosInvoiceAsync(order, recipients, bcc);
    }

    /** Overload cho đơn sỉ/lẻ. */
    public void sendIssuedInvoiceIfConfigured(Order order) {
        if (order == null) return;
        if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) return;
        String taxCode = order.getTaxCode();
        if (taxCode == null || taxCode.isBlank()) return;    // khách lẻ — bỏ qua
        String email = order.getInvoiceEmail();
        String bcc = normalizeBcc();
        if ((email == null || email.isBlank()) && (bcc == null || bcc.isEmpty())) return;
        if (mailSenderProvider.getIfAvailable() == null) {
            log.warn("[InvoiceMail] SMTP chưa cấu hình — bỏ qua auto-send HĐ {}",
                    order.getEInvoiceNo());
            return;
        }
        String[] recipients = email != null ? parseAndFilterRecipients(email) : new String[0];
        if (recipients.length == 0 && (bcc == null || bcc.isEmpty())) return;
        self.doSendSaleInvoiceAsync(order, recipients, bcc);
    }

    // ═══════════════════════════════════════════════════════════════
    // Async workers — chỉ log lỗi, không throw (controller đã trả về).
    // Public để proxy @Async hoạt động khi gọi qua `self`.
    // ═══════════════════════════════════════════════════════════════

    @Async
    public void doSendPosInvoiceAsync(PosOrder order, String[] recipients, String bcc) {
        try {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null) {
                log.error("[InvoiceMail][async] SMTP không khả dụng — hóa đơn {} không gửi được.",
                        order.getEInvoiceNo());
                return;
            }
            byte[] pdf = fetchPdf(order.getEInvoiceNo(), order.getEInvoiceTemplateCode());
            MimeMessage msg = buildMessage(sender, recipients, bcc,
                    "Hóa đơn điện tử " + order.getEInvoiceNo(),
                    buildBody(order),
                    "HoaDon_" + order.getEInvoiceNo() + ".pdf",
                    pdf);
            sender.send(msg);
            log.info("[InvoiceMail][async] Đã gửi hóa đơn {} tới {} (BCC {})",
                    order.getEInvoiceNo(),
                    recipients.length == 0 ? "(empty TO)" : String.join(", ", recipients),
                    bcc == null || bcc.isEmpty() ? "-" : bcc);
        } catch (Exception e) {
            log.error("[InvoiceMail][async] Gửi hóa đơn {} THẤT BẠI: {}",
                    order.getEInvoiceNo(), e.getMessage(), e);
        }
    }

    @Async
    public void doSendSaleInvoiceAsync(Order order, String[] recipients, String bcc) {
        try {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null) {
                log.error("[InvoiceMail][async] SMTP không khả dụng — hóa đơn {} không gửi được.",
                        order.getEInvoiceNo());
                return;
            }
            byte[] pdf = fetchPdf(order.getEInvoiceNo(), order.getEInvoiceTemplateCode());
            MimeMessage msg = buildMessage(sender, recipients, bcc,
                    "Hóa đơn điện tử " + order.getEInvoiceNo(),
                    buildBody(order),
                    "HoaDon_" + order.getEInvoiceNo() + ".pdf",
                    pdf);
            sender.send(msg);
            log.info("[InvoiceMail][async] Đã gửi hóa đơn {} tới {} (BCC {})",
                    order.getEInvoiceNo(),
                    recipients.length == 0 ? "(empty TO)" : String.join(", ", recipients),
                    bcc == null || bcc.isEmpty() ? "-" : bcc);
        } catch (Exception e) {
            log.error("[InvoiceMail][async] Gửi hóa đơn {} THẤT BẠI: {}",
                    order.getEInvoiceNo(), e.getMessage(), e);
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════

    private byte[] fetchPdf(String invoiceNo, String templateCode) {
        String base64 = einvoiceService.getInvoicePdfBase64(invoiceNo, templateCode);
        if (base64 == null || base64.isBlank()) {
            throw new RuntimeException("Không lấy được file PDF hóa đơn " + invoiceNo + " từ Viettel.");
        }
        return Base64.getDecoder().decode(base64);
    }

    private MimeMessage buildMessage(JavaMailSender sender,
                                     String[] recipients,
                                     String bcc,
                                     String subject,
                                     String body,
                                     String attachName,
                                     byte[] pdf) throws Exception {
        MimeMessage msg = sender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(msg, true, "UTF-8");
        if (fromAddress != null && !fromAddress.isBlank()) {
            helper.setFrom(fromAddress, senderName);
        }
        if (recipients.length > 0) {
            helper.setTo(recipients);
        }
        if (bcc != null && !bcc.isEmpty()) {
            helper.setBcc(bcc);
        }
        helper.setSubject(subject);
        helper.setText(body, false);
        helper.addAttachment(attachName, new ByteArrayResource(pdf));
        return msg;
    }

    /**
     * Tách nhiều email ngăn cách bởi ';' ',' hoặc khoảng trắng → mảng
     * đã trim, bỏ rỗng, bỏ địa chỉ trùng với {@link #defaultBcc}
     * (case-insensitive) và bỏ địa chỉ lặp.
     */
    private String[] parseAndFilterRecipients(String raw) {
        if (raw == null || raw.isBlank()) return new String[0];
        String bcc = normalizeBcc();
        Set<String> seen = new LinkedHashSet<>();
        return Arrays.stream(raw.split("[;,\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .filter(s -> bcc == null || bcc.isEmpty() || !s.equalsIgnoreCase(bcc))
                .filter(seen::add) // bỏ duplicate
                .toArray(String[]::new);
    }

    /** Normalize defaultBcc: trim, lowercase. Null/blank → empty string. */
    private String normalizeBcc() {
        if (defaultBcc == null) return "";
        String s = defaultBcc.trim();
        return s.toLowerCase();
    }

    private String buildBody(PosOrder order) {
        String name = order.getInvoiceCompanyName() != null && !order.getInvoiceCompanyName().isBlank()
                ? order.getInvoiceCompanyName() : "Quý khách";
        return "Kính gửi " + name + ",\n\n"
                + senderName + " gửi Quý khách hóa đơn điện tử số " + order.getEInvoiceNo()
                + " cho đơn hàng " + order.getOrderCode() + ".\n"
                + "File hóa đơn (PDF) được đính kèm trong email này.\n\n"
                + "Trân trọng cảm ơn.";
    }

    private String buildBody(Order order) {
        String name = order.getCompanyName() != null && !order.getCompanyName().isBlank()
                ? order.getCompanyName() : "Quý khách";
        return "Kính gửi " + name + ",\n\n"
                + senderName + " gửi Quý khách hóa đơn điện tử số " + order.getEInvoiceNo()
                + " cho đơn hàng " + order.getOrderCode() + ".\n"
                + "File hóa đơn (PDF) được đính kèm trong email này.\n\n"
                + "Trân trọng cảm ơn.";
    }
}
