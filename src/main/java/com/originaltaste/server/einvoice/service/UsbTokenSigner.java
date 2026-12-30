package com.originaltaste.server.einvoice.service;

import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Enumeration;

/**
 * Ký số bằng USB token WinCA qua PKCS#11.
 *
 * Luồng:
 *  1. Load PKCS#11 provider từ winca_csp11_v1.dll
 *  2. Mở KeyStore bằng PIN
 *  3. Tìm PrivateKey trong slot
 *  4. Ký hashData (SHA256withRSA) → trả về Base64 signature
 */
@Component
@Log4j2
public class UsbTokenSigner {

    private final ViettelEInvoiceConfig config;

    public UsbTokenSigner(ViettelEInvoiceConfig config) {
        this.config = config;
    }

    /**
     * Pre-check USB token trước khi bắt đầu luồng ký.
     * Dùng để fail nhanh — nếu token không truy cập được thì KHÔNG gọi
     * Viettel GetHash, tránh để lại phiên ký treo bên Viettel (dẫn tới lỗi
     * "Tồn tại hóa đơn đang trong quá trình xử lý" ở lần retry sau).
     *
     * Dịch các mã lỗi PKCS#11 phổ biến sang thông báo tiếng Việt:
     *   CKR_SLOT_ID_INVALID     → slot không tồn tại / USB chưa cắm
     *   CKR_TOKEN_NOT_PRESENT   → đã nhận slot nhưng token bị rút
     *   CKR_PIN_INCORRECT       → PIN sai
     *   CKR_PIN_LOCKED          → token bị khoá
     *   library not found       → DLL path sai hoặc chưa cài driver
     */
    public void verifyAccessible() {
        try {
            String pkcs11Config = buildPkcs11Config();
            Provider provider = loadPkcs11Provider(pkcs11Config);
            Security.addProvider(provider);

            KeyStore ks = KeyStore.getInstance("PKCS11", provider);
            ks.load(null, config.getPkcs11Pin().toCharArray());

            // Chỉ cần đọc được aliases là OK — không cần tìm private key.
            int n = countAliases(ks);
            log.info("[UsbToken] Pre-check OK, {} aliases", n);
        } catch (Exception e) {
            String msg = translatePkcsError(e);
            log.error("[UsbToken] Pre-check FAILED: {}", msg, e);
            throw new RuntimeException(msg, e);
        }
    }

    private String translatePkcsError(Throwable e) {
        String raw = e.toString();
        Throwable cur = e;
        while (cur != null) {
            raw = raw + " | " + cur.getMessage();
            cur = cur.getCause();
        }
        String up = raw == null ? "" : raw.toUpperCase();

        if (up.contains("CKR_SLOT_ID_INVALID")) {
            return "USB token không sẵn sàng (slot " + config.getPkcs11SlotIndex()
                    + " không tồn tại). Kiểm tra: (1) USB token đã cắm vào máy server chưa, "
                    + "(2) driver WinCA đã cài, (3) nếu cắm nhiều slot thì đổi pkcs11-slot-index "
                    + "trong application.yml cho đúng.";
        }
        if (up.contains("CKR_TOKEN_NOT_PRESENT")) {
            return "USB token chưa cắm vào server (slot có nhưng không có token).";
        }
        if (up.contains("CKR_PIN_INCORRECT")) {
            return "PIN USB token sai — kiểm tra pkcs11-pin trong application.yml.";
        }
        if (up.contains("CKR_PIN_LOCKED")) {
            return "USB token bị khoá do nhập PIN sai nhiều lần — cần mở khoá bằng tool của Viettel/WinCA.";
        }
        if (up.contains("LIBRARY") && (up.contains("NOT FOUND") || up.contains("CANNOT"))) {
            return "Không load được thư viện PKCS#11 (" + config.getPkcs11LibraryPath()
                    + "). Kiểm tra đường dẫn và đã cài driver WinCA chưa.";
        }
        if (up.contains("INITIALIZATION FAILED")) {
            return "USB token không khởi tạo được — có thể token chưa cắm, driver chưa chạy, "
                    + "hoặc slot index sai. Chi tiết: " + e.getMessage();
        }
        return "Lỗi USB token: " + e.getMessage();
    }

    /**
     * Ký chuỗi hashData nhận từ Viettel bằng USB token WinCA.
     *
     * @param hashData chuỗi hash Viettel trả về (plain string, không phải hex)
     * @return chữ ký Base64
     */
    public String sign(String hashData) {
        try {
            log.info("[UsbToken] Bắt đầu ký, libraryPath={}", config.getPkcs11LibraryPath());

            // 1. Tạo PKCS#11 config string
            String pkcs11Config = buildPkcs11Config();
            log.debug("[UsbToken] PKCS#11 config:\n{}", pkcs11Config);

            // 2. Load SunPKCS11 provider
            Provider provider = loadPkcs11Provider(pkcs11Config);
            Security.addProvider(provider);

            // 3. Mở KeyStore PKCS#11 bằng PIN
            KeyStore ks = KeyStore.getInstance("PKCS11", provider);
            char[] pin = config.getPkcs11Pin().toCharArray();
            ks.load(null, pin);
            log.info("[UsbToken] KeyStore loaded, aliases count={}", countAliases(ks));

            // 4. Tìm PrivateKey
            PrivateKey privateKey = findPrivateKey(ks, pin);
            if (privateKey == null) {
                throw new RuntimeException("Không tìm thấy PrivateKey trong USB token");
            }

            // 5. Ký hashData
            // QUAN TRỌNG: Signature.getInstance phải chỉ định ĐÚNG provider
            // SunPKCS11 đã load key (vd SunPKCS11-UsbTokenSigner). Nếu không,
            // JVM sẽ chọn default provider (SunRsaSign) — provider đó không
            // hiểu P11RSAPrivateKeyInternal → ném InvalidKeyException:
            // "No installed provider supports this key".
            Signature sig = Signature.getInstance("SHA256withRSA", provider);
            sig.initSign(privateKey);
            sig.update(hashData.getBytes(StandardCharsets.UTF_8));
            byte[] signatureBytes = sig.sign();

            String result = Base64.getEncoder().encodeToString(signatureBytes);
            log.info("[UsbToken] Ký thành công, signature length={}", result.length());
            return result;

        } catch (Exception e) {
            // Nếu đã là RuntimeException (vd lỗi từ findPrivateKey) thì ném
            // nguyên — tránh double-wrap thành "Lỗi ký USB token: Lỗi ký USB token:".
            if (e instanceof RuntimeException re
                    && re.getMessage() != null
                    && re.getMessage().startsWith("Lỗi ký USB token:")) {
                throw re;
            }
            log.error("[UsbToken] Lỗi ký: {}", e.getMessage(), e);
            throw new RuntimeException("Lỗi ký USB token: " + e.getMessage(), e);
        }
    }

    /**
     * Lấy certificateSerial từ USB token (để gửi lên Viettel ở bước GetHash).
     * Dùng khi không config sẵn trong application.yml.
     */
    public String getCertificateSerial() {
        if (config.getCertificateSerial() != null && !config.getCertificateSerial().isBlank()) {
            return config.getCertificateSerial();
        }
        try {
            String pkcs11Config = buildPkcs11Config();
            Provider provider = loadPkcs11Provider(pkcs11Config);
            Security.addProvider(provider);

            KeyStore ks = KeyStore.getInstance("PKCS11", provider);
            ks.load(null, config.getPkcs11Pin().toCharArray());

            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (ks.isCertificateEntry(alias) || ks.isKeyEntry(alias)) {
                    X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
                    if (cert != null) {
                        String serial = cert.getSerialNumber().toString(16);
                        log.info("[UsbToken] Found cert serial={}", serial);
                        return serial;
                    }
                }
            }
            throw new RuntimeException("Không tìm thấy certificate trong USB token");
        } catch (Exception e) {
            throw new RuntimeException("Lỗi đọc certificateSerial: " + e.getMessage(), e);
        }
    }

    // ──────────────────────────────────────────────
    // Private helpers
    // ──────────────────────────────────────────────

    private String buildPkcs11Config() {
        // QUAN TRỌNG: dùng `slotListIndex` (0-based index vào danh sách slot
        // enumerate được), KHÔNG dùng `slot` (slot ID). WINCA token không có
        // slot ID = 0 → `slot=0` gây CKR_SLOT_ID_INVALID. `slotListIndex=0`
        // luôn trỏ tới slot đầu tiên thực tế. Khớp với ToolsTokenService
        // (endpoint /api/tools/sign đã chạy OK).
        return String.format(
                "--%nname=UsbTokenSigner%nlibrary=%s%nshowInfo=true%nslotListIndex=%d",
                config.getPkcs11LibraryPath().replace("\\", "/"),
                config.getPkcs11SlotIndex()
        );
    }

    private Provider loadPkcs11Provider(String configString) throws Exception {
        // configString đã bắt đầu bằng "--" (do buildPkcs11Config), nên
        // truyền thẳng vào configure(), KHÔNG prepend "--" lần nữa — nếu
        // không sẽ thành "----..." và SunPKCS11 parse sai.
        Provider p = Security.getProvider("SunPKCS11");
        if (p != null) {
            return p.configure(configString);
        }
        Class<?> cls = Class.forName("sun.security.pkcs11.SunPKCS11");
        p = (Provider) cls.getDeclaredConstructor().newInstance();
        return p.configure(configString);
    }

    private PrivateKey findPrivateKey(KeyStore ks, char[] pin) throws Exception {
        // Ưu tiên alias được config sẵn
        String configAlias = config.getPkcs11LibraryPath(); // dùng tạm
        // thực ra lấy từ config.getKeyAlias() nếu có

        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            log.debug("[UsbToken] Found alias: {}", alias);
            if (ks.isKeyEntry(alias)) {
                Key key = ks.getKey(alias, pin);
                if (key instanceof PrivateKey) {
                    log.info("[UsbToken] Using key alias={}", alias);
                    return (PrivateKey) key;
                }
            }
        }
        return null;
    }

    private int countAliases(KeyStore ks) {
        try {
            int count = 0;
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) { aliases.nextElement(); count++; }
            return count;
        } catch (Exception e) { return -1; }
    }
}