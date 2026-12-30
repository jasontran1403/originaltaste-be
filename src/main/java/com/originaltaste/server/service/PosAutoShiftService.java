package com.originaltaste.server.service;

import com.originaltaste.server.config.PosInvoiceCopyConfig;
import com.originaltaste.server.entity.User;
import com.originaltaste.server.entity.pos.PosShift;
import com.originaltaste.server.enumtype.ShiftStatus;
import com.originaltaste.server.repository.UserRepository;
import com.originaltaste.server.repository.pos.PosShiftDenominationRepository;
import com.originaltaste.server.repository.pos.PosShiftRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Auto-open ca cho tài khoản bắc cầu (ot-447hvb, store OT-447HVB).
 *
 * Tài khoản này KHÔNG đóng ca — mục đích chỉ để nhận các đơn copy từ 447hvb
 * (để xuất hóa đơn). Vì vậy:
 *   - Mỗi khi có đơn copy cần push qua → đảm bảo có 1 ca OPEN.
 *   - Cron mỗi sáng 00:05 → nếu ca chưa có cho ngày mới → mở ca mới.
 *   - Không nhập kho (openInventory rỗng), không nhập tiền đầu ca.
 *
 * Nếu sau này tài khoản này hoạt động bình thường → vô hiệu hóa service này
 * bằng cách set pos.invoice-copy.enabled = false.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class PosAutoShiftService {

    private final PosInvoiceCopyConfig       cfg;
    private final PosShiftRepository         shiftRepo;
    private final PosShiftDenominationRepository denomRepo;
    private final UserRepository             userRepo;

    /**
     * Đảm bảo có 1 ca đang mở cho target. Tạo mới nếu chưa có.
     * Gọi từ PosOrderCopyService ngay trước khi copy đơn.
     */
    @Transactional
    public PosShift ensureOpenShiftForTarget() {
        return shiftRepo.findOpenShiftByStoreId(
                        cfg.getTargetStoreId(), cfg.getTargetUserId(), ShiftStatus.OPEN)
                .orElseGet(this::openShiftForTarget);
    }

    /**
     * Cron mỗi ngày lúc 00:05 (Asia/Ho_Chi_Minh).
     * - Nếu ca OPEN cho target đã tồn tại → bỏ qua.
     * - Nếu chưa → mở ca mới cho ngày hôm nay.
     *
     * Chạy sau menu sync cron (00:00) để nếu menu vừa đồng bộ xong, ca mở ngay sau.
     */
    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Ho_Chi_Minh")
    @Transactional
    public void dailyEnsureOpenShift() {
        if (!cfg.isEnabled()) return;
        try {
            PosShift s = ensureOpenShiftForTarget();
            log.info("[AutoShift] Daily check — target shift #{} status={}",
                    s.getId(), s.getStatus());
        } catch (Exception e) {
            log.error("[AutoShift] Daily cron error", e);
        }
    }

    /**
     * Mở ca mới cho target. Dùng các giá trị mặc định tối thiểu:
     *  - openingCash = 0
     *  - openDenominations = 1 row dummy (0 × 0) để không vi phạm nếu có
     *    foreign-key check downstream; trong report chúng ta đã filter
     *    isCopied nên ca này không ảnh hưởng.
     *  - openInventory rỗng (không nhập kho).
     */
    private PosShift openShiftForTarget() {
        User targetUser = userRepo.findById(cfg.getTargetUserId())
                .orElseThrow(() -> new RuntimeException(
                        "Target user (id=" + cfg.getTargetUserId() + ") not found"));

        String today = LocalDate.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        boolean isFirstShift = !shiftRepo
                .existsShiftByStoreAndDate(cfg.getTargetStoreId(), today);

        long now = System.currentTimeMillis();
        PosShift shift = PosShift.builder()
                .openedBy(targetUser)
                .staffName(cfg.getTargetShiftStaffName())
                .status(ShiftStatus.OPEN)
                .storeId(cfg.getTargetStoreId())
                .openTime(now)
                .shiftDate(today)
                .isFirstShiftOfDay(isFirstShift)
                .openingCash(BigDecimal.ZERO)
                .build();
        shift = shiftRepo.save(shift);

        // Mệnh giá tiền đầu ca rỗng (0 tiền). Nếu DB bắt buộc ≥1 row:
        // uncomment block này để chèn 1 row dummy 0×0.
        // denomRepo.save(PosShiftDenomination.builder()
        //        .shift(shift).denomination(0).quantity(0).build());

        log.info("[AutoShift] Opened new shift #{} for target (store={}, user={}, date={})",
                shift.getId(), cfg.getTargetStoreId(),
                cfg.getTargetUserId(), today);
        return shift;
    }
}