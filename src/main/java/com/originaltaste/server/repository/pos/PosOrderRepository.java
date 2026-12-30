package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.entity.pos.PosShift;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PosOrderRepository extends JpaRepository<PosOrder, Long> {

    /**
     * Mã đơn app (appOrderCode) của các đơn POS bán qua 1 kênh sàn, theo store,
     * tạo trong khoảng thời gian. Dùng đối chiếu kết ca với đơn sàn.
     * Bỏ đơn copy (bắc cầu hóa đơn) và đơn đã hủy.
     */
    @Query("""
        SELECT o.appOrderCode FROM PosOrder o
        WHERE o.store.id = :storeId
          AND o.orderSource = :orderSource
          AND o.createdAt BETWEEN :fromTs AND :toTs
          AND (o.isCopied = false OR o.isCopied IS NULL)
          AND o.status <> com.originaltaste.server.enumtype.PosOrderStatus.CANCELLED
          AND o.appOrderCode IS NOT NULL
    """)
    List<String> findAppOrderCodesByStoreAndSource(
            @Param("storeId") Long storeId,
            @Param("orderSource") com.originaltaste.server.enumtype.OrderSource orderSource,
            @Param("fromTs") Long fromTs,
            @Param("toTs") Long toTs);

    // ═══════════════════════════════════════════════════════════════
    // CÁC QUERY BÁO CÁO / THỐNG KÊ / LOYALTY
    //   → ĐỀU filter is_copied = 0 để không đếm đơn copy bắc cầu hóa đơn.
    // ═══════════════════════════════════════════════════════════════

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(created_at / 1000)) AS date,
           SUM(final_amount) AS daily_revenue
    FROM pos_order
    WHERE store_id = :storeId
      AND created_at BETWEEN :fromTs AND :toTs
      AND status = 'COMPLETED'
      AND is_copied = 0
    GROUP BY date
    ORDER BY date
    """, nativeQuery = true)
    List<Object[]> findDailyRevenue(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
           FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
           SUM(oi.quantity) AS product_count,
           SUM(oi.subtotal) AS total_revenue
    FROM pos_order o
    JOIN pos_order_item oi ON oi.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND o.status NOT IN ('CANCELLED', 'DELETED')
      AND o.is_copied = 0
    GROUP BY date, minute_of_day
    ORDER BY date, minute_of_day
    """, nativeQuery = true)
    List<Object[]> findProductHeatmapByMinute(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
           FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
           SUM(oi.quantity) AS product_count,
           SUM(oi.subtotal) AS total_revenue
    FROM pos_order o
    JOIN pos_order_item oi ON oi.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND o.status NOT IN ('CANCELLED', 'DELETED')
      AND o.is_copied = 0
      AND oi.product_name IN (:productNames)
    GROUP BY date, minute_of_day
    ORDER BY date, minute_of_day
    """, nativeQuery = true)
    List<Object[]> findProductHeatmapByMinuteAndProductNames(
            @Param("storeId")      Long storeId,
            @Param("fromTs")       long fromTs,
            @Param("toTs")         long toTs,
            @Param("productNames") List<String> productNames
    );

    // ═══════════ INGREDIENT HEATMAP ═══════════

    @Query(value = """
    SELECT sub.date, sub.minute_of_day,
           SUM(sub.ing_count)  AS ingredient_count,
           SUM(sub.order_rev)  AS total_revenue
    FROM (
        SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
               FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
               SUM(oii.selected_count * oi.quantity) AS ing_count,
               MAX(o.total_amount) AS order_rev
        FROM pos_order o
        JOIN pos_order_item oi ON oi.order_id = o.id
        JOIN pos_order_item_ingredient oii ON oii.order_item_id = oi.id
        JOIN pos_ingredient ing ON ing.id = oii.ingredient_id
        WHERE o.store_id = :storeId
          AND o.created_at BETWEEN :fromTs AND :toTs
          AND o.status NOT IN ('CANCELLED', 'DELETED')
          AND o.is_copied = 0
          AND ing.ingredient_type = 'MAIN'
          AND ing.store_id = :storeId
        GROUP BY date, minute_of_day, o.id
    ) sub
    GROUP BY sub.date, sub.minute_of_day
    ORDER BY sub.date, sub.minute_of_day
    """, nativeQuery = true)
    List<Object[]> findIngredientHeatmapByMinute(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
    SELECT sub.date, sub.minute_of_day,
           SUM(sub.ing_count)  AS ingredient_count,
           SUM(sub.order_rev)  AS total_revenue
    FROM (
        SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
               FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
               SUM(oii.selected_count * oi.quantity) AS ing_count,
               MAX(o.total_amount) AS order_rev
        FROM pos_order o
        JOIN pos_order_item oi ON oi.order_id = o.id
        JOIN pos_order_item_ingredient oii ON oii.order_item_id = oi.id
        WHERE o.store_id = :storeId
          AND o.created_at BETWEEN :fromTs AND :toTs
          AND o.status NOT IN ('CANCELLED', 'DELETED')
          AND o.is_copied = 0
          AND oii.ingredient_id IN (:ingredientIds)
        GROUP BY date, minute_of_day, o.id
    ) sub
    GROUP BY sub.date, sub.minute_of_day
    ORDER BY sub.date, sub.minute_of_day
    """, nativeQuery = true)
    List<Object[]> findIngredientHeatmapByMinuteAndIds(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        long fromTs,
            @Param("toTs")          long toTs,
            @Param("ingredientIds") List<Long> ingredientIds
    );

    // ═══════════ ORDER SEARCH ═══════════
    // GHI CHÚ: searchByStore/searchAll/findByStoreIdAndTimeRange/findAllByTimeRange
    //         KHÔNG filter isCopied vì các page "Quản lý hóa đơn" cần thấy đơn
    //         copy ở store 9 để phát hành hóa đơn.

    @Query("""
    SELECT o FROM PosOrder o
    WHERE o.store.id = :storeId
      AND o.status NOT IN ('DELETED')
      AND o.createdAt BETWEEN :fromTs AND :toTs
      AND (:q IS NULL OR :q = '' OR
           o.orderCode LIKE %:q% OR
           o.customerName LIKE %:q% OR
           o.customerPhone LIKE %:q%)
    ORDER BY o.createdAt DESC
""")
    Page<PosOrder> searchByStore(
            @Param("storeId") Long storeId,
            @Param("fromTs")  Long fromTs,
            @Param("toTs")    Long toTs,
            @Param("q")       String q,
            Pageable pageable);

    @Query("""
    SELECT o FROM PosOrder o
    WHERE o.status NOT IN ('DELETED')
      AND o.createdAt BETWEEN :fromTs AND :toTs
      AND (:q IS NULL OR :q = '' OR
           o.orderCode LIKE %:q% OR
           o.customerName LIKE %:q% OR
           o.customerPhone LIKE %:q%)
    ORDER BY o.createdAt DESC
""")
    Page<PosOrder> searchAll(
            @Param("fromTs") Long fromTs,
            @Param("toTs")   Long toTs,
            @Param("q")      String q,
            Pageable pageable);

    Optional<PosOrder> findByInvoiceToken(String invoiceToken);

    Optional<PosOrder> findByOrderCode(String orderCode);

    /**
     * Phase #46 — Fetch PosOrder + eager load items để tránh LazyInit khi
     * EInvoiceController đẩy entity qua service build HĐ. OSIV không luôn
     * bảo vệ được do autoIssueService.tryClaim mở transaction riêng có thể
     * evict entity. DISTINCT tránh Cartesian product khi JOIN FETCH collection.
     */
    @Query("SELECT DISTINCT o FROM PosOrder o LEFT JOIN FETCH o.items WHERE o.orderCode = :code")
    Optional<PosOrder> findByOrderCodeWithItems(@Param("code") String code);

    @Query("SELECT DISTINCT o FROM PosOrder o LEFT JOIN FETCH o.items WHERE o.appOrderCode = :code")
    Optional<PosOrder> findByAppOrderCodeWithItems(@Param("code") String code);

    @Query("SELECT o FROM PosOrder o WHERE o.eInvoiceNo = :invoiceNo")
    Optional<PosOrder> findByEInvoiceNo(@Param("invoiceNo") String invoiceNo);

    @Query("SELECT o FROM PosOrder o WHERE o.giftEInvoiceNo = :invoiceNo")
    Optional<PosOrder> findByGiftEInvoiceNo(@Param("invoiceNo") String invoiceNo);

    // 2026-12-18: Có thể có >1 đơn trùng số hóa đơn (dữ liệu cũ / phát hành lại) →
    //   dùng bản trả List để tra mẫu số, tránh NonUniqueResultException.
    @Query("SELECT o FROM PosOrder o WHERE o.eInvoiceNo = :invoiceNo")
    List<PosOrder> findAllByEInvoiceNo(@Param("invoiceNo") String invoiceNo);

    @Query("SELECT o FROM PosOrder o WHERE o.giftEInvoiceNo = :invoiceNo")
    List<PosOrder> findAllByGiftEInvoiceNo(@Param("invoiceNo") String invoiceNo);

    Optional<PosOrder> findByAppOrderCode(String appOrderCode);

    @Query("""
        SELECT o FROM PosOrder o
        WHERE o.store.id = :storeId
          AND o.createdAt BETWEEN :fromTs AND :toTs
          AND o.status NOT IN ('DELETED')
        ORDER BY o.createdAt DESC
    """)
    org.springframework.data.domain.Page<PosOrder> findByStoreIdAndTimeRange(
            @Param("storeId") Long storeId,
            @Param("fromTs")  Long fromTs,
            @Param("toTs")    Long toTs,
            org.springframework.data.domain.Pageable pageable);

    @Query("""
        SELECT o FROM PosOrder o
        WHERE o.createdAt BETWEEN :fromTs AND :toTs
          AND o.status NOT IN ('DELETED')
        ORDER BY o.createdAt DESC
    """)
    org.springframework.data.domain.Page<PosOrder> findAllByTimeRange(
            @Param("fromTs") Long fromTs,
            @Param("toTs")   Long toTs,
            org.springframework.data.domain.Pageable pageable);

    @Query("""
    SELECT o FROM PosOrder o
    WHERE o.store.id = :storeId
      AND o.customerPhone = :phone
      AND o.status NOT IN ('DELETED')
      AND o.isCopied = false
    ORDER BY o.createdAt DESC
    """)
    Page<PosOrder> findByStoreIdAndCustomerPhone(
            @Param("storeId") Long storeId,
            @Param("phone")   String phone,
            Pageable pageable);

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(created_at / 1000)) AS date,
           FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(created_at / 1000))) / 60) AS minute_of_day,
           COUNT(*) AS order_count,
           SUM(total_amount) AS total_revenue
    FROM pos_order
    WHERE store_id = :storeId
      AND created_at BETWEEN :fromTs AND :toTs
      AND status NOT IN ('CANCELLED', 'DELETED')
      AND is_copied = 0
    GROUP BY date, minute_of_day
    ORDER BY date, minute_of_day
    """, nativeQuery = true)
    List<Object[]> findHeatmapDataByMinute(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
           FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
           COUNT(DISTINCT o.id) AS order_count,
           SUM(o.total_amount) AS total_revenue
    FROM pos_order o
    JOIN pos_order_item oi ON oi.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND o.status NOT IN ('CANCELLED', 'DELETED')
      AND o.is_copied = 0
      AND oi.product_name IN (:productNames)
    GROUP BY date, minute_of_day
    ORDER BY date, minute_of_day
    """, nativeQuery = true)
    List<Object[]> findHeatmapDataByMinuteAndProductNames(
            @Param("storeId")      Long storeId,
            @Param("fromTs")       long fromTs,
            @Param("toTs")         long toTs,
            @Param("productNames") List<String> productNames
    );

    @Query(value = """
    SELECT DISTINCT oi.product_name
    FROM pos_order_item oi
    JOIN pos_order o ON oi.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND o.status NOT IN ('CANCELLED', 'DELETED')
      AND o.is_copied = 0
    ORDER BY oi.product_name ASC
    """, nativeQuery = true)
    List<String> findDistinctProductNamesByStoreAndTimeRange(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(o.created_at / 1000)) AS date,
           FLOOR(TIME_TO_SEC(TIME(FROM_UNIXTIME(o.created_at / 1000))) / 60) AS minute_of_day,
           COUNT(*) AS order_count,
           SUM(o.total_amount) AS total_revenue
    FROM pos_order o
    JOIN pos_order_item oi ON oi.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND o.status NOT IN ('CANCELLED', 'DELETED')
      AND o.is_copied = 0
      AND oi.product_id IN (:productIds)
    GROUP BY date, minute_of_day
    ORDER BY date, minute_of_day
    """, nativeQuery = true)
    List<Object[]> findHeatmapDataByMinuteAndProducts(
            @Param("storeId")     Long storeId,
            @Param("fromTs")      long fromTs,
            @Param("toTs")        long toTs,
            @Param("productIds")  List<Long> productIds
    );

    @Query("""
        SELECT o.customerPhone, SUM(o.finalAmount)
        FROM PosOrder o
        WHERE o.customerPhone IS NOT NULL
          AND o.status = 'COMPLETED'
          AND o.createdAt BETWEEN :from AND :to
          AND o.isCopied = false
        GROUP BY o.customerPhone
    """)
    List<Object[]> sumSpendByCustomerInRange(
            @Param("from") Long from, @Param("to") Long to);

    @Query("""
        SELECT o.customerPhone, SUM(o.finalAmount)
        FROM PosOrder o
        WHERE o.store.id = :storeId
          AND o.customerPhone IS NOT NULL
          AND o.status NOT IN ('DELETED', 'CANCELLED')
          AND o.isCopied = false
        GROUP BY o.customerPhone
    """)
    List<Object[]> sumLifetimeSpendByStore(@Param("storeId") Long storeId);

    @Query("""
        SELECT COALESCE(SUM(o.finalAmount), 0)
        FROM PosOrder o
        WHERE o.store.id = :storeId
          AND o.customerPhone = :phone
          AND o.status NOT IN ('DELETED', 'CANCELLED')
          AND o.isCopied = false
    """)
    java.math.BigDecimal sumLifetimeSpendByPhone(
            @Param("storeId") Long storeId, @Param("phone") String phone);

    // GHI CHÚ: findByShiftOrderByCreatedAtDesc không filter isCopied — các
    //         consumer (getShiftReport, PosExcelReportService) filter ở
    //         tầng service để không ảnh hưởng tới các flow khác.
    List<PosOrder> findByShiftOrderByCreatedAtDesc(PosShift shift);

    // 2026-11-20: Đơn của 1 store (bỏ DELETED), mới nhất trước, PHÂN TRANG — cho
    //   store "cầu nối xuất hóa đơn" xem lịch sử dạng bảng + infinity scroll.
    @Query("SELECT o FROM PosOrder o WHERE o.store.id = :storeId "
            + "AND o.status <> 'DELETED' ORDER BY o.createdAt DESC")
    org.springframework.data.domain.Page<PosOrder> findPageByStoreId(
            @Param("storeId") Long storeId,
            org.springframework.data.domain.Pageable pageable);

    // 2026-11-20: LOẠI đơn copy (isCopied=true) khỏi phép lấy MAX. Đơn copy có
    //   orderCode = "<mã gốc>-CP" (vd "POS-20260317-0014-CP") — nếu lọt vào MAX
    //   thì substring sau prefix ra "0014-CP" → Long.parseLong ném
    //   NumberFormatException → KHÔNG tạo được đơn POS. Copy không được tính vào
    //   số thứ tự nên loại hẳn ở đây.
    @Query("SELECT MAX(o.orderCode) FROM PosOrder o "
            + "WHERE o.orderCode LIKE :prefix% AND (o.isCopied IS NULL OR o.isCopied = false)")
    Optional<String> findMaxOrderCodeByPrefix(@Param("prefix") String prefix);

    @Query("SELECT MAX(o.orderCode) FROM PosOrder o "
            + "WHERE o.orderCode LIKE :prefix% AND o.isCopied = true")
    Optional<String> findMaxCopyOrderCodeByPrefix(@Param("prefix") String prefix);

    @Query(value = """
    SELECT
        DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y') AS month,
        YEAR(FROM_UNIXTIME(o.created_at/1000))  AS yr,
        MONTH(FROM_UNIXTIME(o.created_at/1000)) AS mo,
        CASE
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5  AND 11 THEN 1
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN 2
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN 3
            ELSE 0
        END AS shift,
        SUM(o.final_amount) AS revenue,
        COUNT(o.id)         AS orderCount
    FROM pos_order o
    WHERE o.store_id = :storeId
      AND o.status   = 'COMPLETED'
      AND o.is_copied = 0
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND (:categoryNames IS NULL OR EXISTS (
            SELECT 1 FROM pos_order_item i
            WHERE i.order_id = o.id
              AND i.category_name IN (:categoryNames)
      ))
    GROUP BY DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y'),
             YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             CASE WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5 AND 11 THEN 1
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN 2
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN 3
                  ELSE 0 END
    ORDER BY YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             CASE WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5 AND 11 THEN 1
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN 2
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN 3
                  ELSE 0 END
    """, nativeQuery = true)
    List<Object[]> findMonthlyByShift(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    @Query(value = """
    SELECT
        DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y') AS month,
        YEAR(FROM_UNIXTIME(o.created_at/1000))  AS yr,
        MONTH(FROM_UNIXTIME(o.created_at/1000)) AS mo,
        CASE
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5  AND 11 THEN '1 [5h-12h]'
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN '2 [12h-17h]'
            WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN '3 [17h-22h]'
            ELSE 'Khác'
        END AS shiftLabel,
        SUM(o.final_amount) AS revenue,
        COUNT(o.id)         AS orderCount
    FROM pos_order o
    WHERE o.store_id = :storeId
      AND o.status   = 'COMPLETED'
      AND o.is_copied = 0
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND (:categoryNames IS NULL OR EXISTS (
            SELECT 1 FROM pos_order_item i
            WHERE i.order_id = o.id
              AND i.category_name IN (:categoryNames)
      ))
    GROUP BY DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y'),
             YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             CASE WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5 AND 11 THEN '1 [5h-12h]'
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN '2 [12h-17h]'
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN '3 [17h-22h]'
                  ELSE 'Khác' END
    ORDER BY YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             CASE WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5 AND 11 THEN '1 [5h-12h]'
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN '2 [12h-17h]'
                  WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN '3 [17h-22h]'
                  ELSE 'Khác' END
    """, nativeQuery = true)
    List<Object[]> findMonthlyByShiftStacked(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    @Query(value = """
    SELECT
        DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y') AS month,
        YEAR(FROM_UNIXTIME(o.created_at/1000))  AS yr,
        MONTH(FROM_UNIXTIME(o.created_at/1000)) AS mo,
        i.category_name AS categoryName,
        SUM(i.subtotal)  AS revenue,
        SUM(i.quantity)  AS orderCount
    FROM pos_order o
    JOIN pos_order_item i ON i.order_id = o.id
    WHERE o.store_id = :storeId
      AND o.status   = 'COMPLETED'
      AND o.is_copied = 0
      AND o.created_at BETWEEN :fromTs AND :toTs
      AND i.category_name IN (:categoryNames)
    GROUP BY DATE_FORMAT(FROM_UNIXTIME(o.created_at/1000), '%b %Y'),
             YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             i.category_name
    ORDER BY YEAR(FROM_UNIXTIME(o.created_at/1000)),
             MONTH(FROM_UNIXTIME(o.created_at/1000)),
             i.category_name
    """, nativeQuery = true)
    List<Object[]> findMonthlyByCategory(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    @Query(value = """
    SELECT DATE(FROM_UNIXTIME(po.created_at / 1000)) as date,
           FLOOR(HOUR(FROM_UNIXTIME(po.created_at / 1000)) / 2) * 2 as hour_bucket,
           COUNT(*) as order_count,
           SUM(po.final_amount) as total_revenue
    FROM pos_order po
    WHERE po.store_id = :storeId
      AND po.created_at >= :fromTs
      AND po.created_at <= :toTs
      AND po.status != 'CANCELLED'
      AND po.is_copied = 0
    GROUP BY date, hour_bucket
    ORDER BY date, hour_bucket
    """, nativeQuery = true)
    List<Object[]> findHeatmapData(
            @Param("storeId") Long storeId,
            @Param("fromTs")  long fromTs,
            @Param("toTs")    long toTs
    );

    @Query(value = """
        SELECT
            CASE
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5  AND 11 THEN 1
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN 2
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN 3
                ELSE 0
            END AS shift,
            SUM(o.final_amount) AS revenue,
            COUNT(o.id)         AS orderCount
        FROM pos_order o
        WHERE o.store_id = :storeId
          AND o.status   = 'COMPLETED'
          AND o.is_copied = 0
          AND o.created_at BETWEEN :fromTs AND :toTs
          AND (:categoryNames IS NULL OR EXISTS (
                SELECT 1 FROM pos_order_item i
                WHERE i.order_id = o.id
                  AND i.category_name IN (:categoryNames)
          ))
        GROUP BY shift
        ORDER BY shift
        """, nativeQuery = true)
    List<Object[]> findByShiftInRange(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    @Query(value = """
        SELECT
            CASE
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 5  AND 11 THEN '1 [5h-12h]'
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 12 AND 16 THEN '2 [12h-17h]'
                WHEN HOUR(FROM_UNIXTIME(o.created_at/1000)) BETWEEN 17 AND 22 THEN '3 [17h-22h]'
                ELSE 'Khác'
            END AS shiftLabel,
            SUM(o.final_amount) AS revenue,
            COUNT(o.id)         AS orderCount
        FROM pos_order o
        WHERE o.store_id = :storeId
          AND o.status   = 'COMPLETED'
          AND o.is_copied = 0
          AND o.created_at BETWEEN :fromTs AND :toTs
          AND (:categoryNames IS NULL OR EXISTS (
                SELECT 1 FROM pos_order_item i
                WHERE i.order_id = o.id
                  AND i.category_name IN (:categoryNames)
          ))
        GROUP BY shiftLabel
        ORDER BY shiftLabel
        """, nativeQuery = true)
    List<Object[]> findByShiftStackedInRange(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    @Query(value = """
        SELECT
            i.category_name AS categoryName,
            SUM(i.subtotal) AS revenue,
            SUM(i.quantity) AS orderCount
        FROM pos_order o
        JOIN pos_order_item i ON i.order_id = o.id
        WHERE o.store_id = :storeId
          AND o.status   = 'COMPLETED'
          AND o.is_copied = 0
          AND o.created_at BETWEEN :fromTs AND :toTs
          AND i.category_name IN (:categoryNames)
        GROUP BY i.category_name
        ORDER BY i.category_name
        """, nativeQuery = true)
    List<Object[]> findByCategoryInRange(
            @Param("storeId")       Long storeId,
            @Param("fromTs")        Long fromTs,
            @Param("toTs")          Long toTs,
            @Param("categoryNames") List<String> categoryNames
    );

    // ═══════════ Thời điểm lập hóa đơn (invoiceIssuedDate) ═══════════
    // Viettel bắt buộc: trong cùng 1 ký hiệu, hóa đơn số sau phải có thời điểm
    // lập >= hóa đơn số trước (INVOICE_ISSUED_DATE_INVALID). Query này lấy mốc
    // thời gian lớn nhất đã dùng trong dải để chặn trước khi gọi Viettel.
    @Query("""
        SELECT MAX(o.eInvoiceIssuedDate) FROM PosOrder o
        WHERE o.eInvoiceSeries = :series
          AND o.eInvoiceIssuedDate IS NOT NULL
          AND o.id <> :excludeOrderId
    """)
    Long findMaxEInvoiceIssuedDateBySeries(@Param("series") String series,
                                           @Param("excludeOrderId") Long excludeOrderId);

    // ═══════════ NEW METHOD cho PosOrderCopyService ═══════════
    @Query("SELECT o FROM PosOrder o WHERE o.copySourceOrderId = :sourceId AND o.isCopied = true")
    Optional<PosOrder> findByCopySourceOrderId(@Param("sourceId") Long sourceId);

    @Query("""
        SELECT o FROM PosOrder o
        WHERE o.store.id = :storeId
          AND o.isCopied = true
          AND o.status = com.originaltaste.server.enumtype.PosOrderStatus.COMPLETED
          AND (o.eInvoiceNo IS NULL OR o.eInvoiceNo = '')
        ORDER BY o.createdAt ASC, o.id ASC
    """)
    List<PosOrder> findPendingCopyInvoicesForStore(@Param("storeId") Long storeId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
    @Query("""
        UPDATE PosOrder o SET o.eInvoiceStatus = 'ISSUING'
        WHERE o.id = :id
          AND (o.eInvoiceNo IS NULL OR o.eInvoiceNo = '')
          AND (o.eInvoiceStatus IS NULL OR o.eInvoiceStatus NOT IN ('ISSUING', 'ISSUED'))
    """)
    int claimForIssue(@Param("id") Long id);
}