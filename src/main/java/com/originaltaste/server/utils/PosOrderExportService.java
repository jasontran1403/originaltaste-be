// src/main/java/com/nhatnam/server/utils/PosOrderExportService.java
package com.originaltaste.server.utils;

import com.originaltaste.server.dto.PosOrderExportDto;
import com.originaltaste.server.dto.PosOrderEOfficeDto;
import com.originaltaste.server.repository.pos.PosOrderExportRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Log4j2
public class PosOrderExportService {

    private final PosOrderExportRepository exportRepo;
    private final com.originaltaste.server.config.PosInvoiceCopyConfig invoiceCopyConfig;

    private static final ZoneId VN_ZONE  = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_ONLY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DT_FMT    = DateTimeFormatter.ofPattern("HH:mm dd/MM/yy");

    // ── Public API ────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public byte[] exportForStore(Long storeId, String storeName, Long fromMs, Long toMs) {
        List<PosOrderExportDto> rows = exportRepo.findForStore(storeId, fromMs, toMs);
        return buildExcel(rows, fromMs, toMs, storeName, false);
    }

    @Transactional(readOnly = true)
    public byte[] exportForSuperAdmin(Long fromMs, Long toMs) {
        List<PosOrderExportDto> rows = exportRepo.findForAllStores(fromMs, toMs);
        return buildExcel(rows, fromMs, toMs, null, true);
    }

    @Transactional(readOnly = true)
    public byte[] exportForSuperAdmin(Long storeId, String storeName, Long fromMs, Long toMs) {
        List<PosOrderExportDto> rows = exportRepo.findForStore(storeId, fromMs, toMs);
        return buildExcel(rows, fromMs, toMs, storeName, false);
    }

    @Transactional(readOnly = true)
    public byte[] exportForEOffice(Long storeId, String storeName,
                                   String storeAddress, String storePhone,
                                   Long fromMs, Long toMs) {
        List<PosOrderEOfficeDto> rows = exportRepo.findForEOffice(
                storeId, fromMs, toMs, isInvoiceBridgeStore(storeId));
        return buildExcelEOffice(rows, fromMs, toMs, storeName, storeAddress, storePhone);
    }

    private boolean isInvoiceBridgeStore(Long storeId) {
        return storeId != null
                && invoiceCopyConfig != null
                && storeId.longValue() == invoiceCopyConfig.getTargetStoreId();
    }

    // ── Core builder ──────────────────────────────────────────────

    private byte[] buildExcel(List<PosOrderExportDto> rows,
                              Long fromMs, Long toMs,
                              String storeName, boolean allStores) {
        SXSSFWorkbook wb = new SXSSFWorkbook(500);
        wb.setCompressTempFiles(true);

        try {
            SXSSFSheet sheet = wb.createSheet("Orders");
            sheet.setDefaultColumnWidth(18);

            int lastCol = allStores ? 20 : 19;
            // ĐÃ THÊM 1 cột "Mã đơn app" ngay sau "Nguồn".
            int[] colWidths = allStores
                    ? new int[]{30,28,22,20,18,14,12,10,14,18,14,20,16,14,20,14,14,8,8,24,12}
                    : new int[]{28,22,20,18,14,12,10,14,18,14,20,16,14,20,14,14,8,8,24,12};
            for (int i = 0; i < colWidths.length; i++)
                sheet.setColumnWidth(i, colWidths[i] * 256);

            Styles st = new Styles(wb);
            List<CellRangeAddress> merges = new ArrayList<>();

            int rowNum = 0;

            // Title
            Row titleRow = sheet.createRow(rowNum++);
            titleRow.setHeightInPoints(30);
            Cell tc = titleRow.createCell(0);
            tc.setCellValue("BÁO CÁO ĐƠN HÀNG POS");
            tc.setCellStyle(st.title);
            merges.add(new CellRangeAddress(0, 0, 0, lastCol));

            // Subtitle
            Row dateRow = sheet.createRow(rowNum++);
            Cell dc = dateRow.createCell(0);
            dc.setCellValue("Khoảng thời gian: từ ngày " + fmtDate(fromMs) + " đến ngày " + fmtDate(toMs));
            dc.setCellStyle(st.subtitle);
            merges.add(new CellRangeAddress(1, 1, 0, lastCol));
            rowNum++; // blank row

            // Header — thêm "Mã đơn app" ngay sau "Nguồn".
            String[] headers = allStores
                    ? new String[]{"Xe / Store","Ca làm việc","OrderID#",
                    "Tên KH","SĐT KH","Số tiền","Giảm giá","VAT","Tổng cuối",
                    "Thời gian","Nguồn","Mã đơn app","Thanh toán",
                    "Danh mục","Tên món","Giá gốc","Giá bán","% Giảm","SL","Nguyên liệu","Số lượng NL"}
                    : new String[]{"Ca làm việc","OrderID#",
                    "Tên KH","SĐT KH","Số tiền","Giảm giá","VAT","Tổng cuối",
                    "Thời gian","Nguồn","Mã đơn app","Thanh toán",
                    "Danh mục","Tên món","Giá gốc","Giá bán","% Giảm","SL","Nguyên liệu","Số lượng NL"};

            Row hRow = sheet.createRow(rowNum++);
            hRow.setHeightInPoints(22);
            for (int i = 0; i < headers.length; i++) {
                Cell c = hRow.createCell(i);
                c.setCellValue(headers[i]);
                c.setCellStyle(st.header);
            }

            // Data
            rowNum = allStores
                    ? writeAllStores(sheet, rows, rowNum, st, merges)
                    : writeSingleStore(sheet, rows, rowNum, st, merges);

            for (CellRangeAddress region : merges) {
                sheet.addMergedRegionUnsafe(region);
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();

        } catch (Exception e) {
            log.error("[EXPORT] Excel build error", e);
            throw new RuntimeException("Lỗi tạo file Excel: " + e.getMessage(), e);
        } finally {
            try { wb.dispose(); } catch (Exception ignore) {}
            try { wb.close(); } catch (Exception ignore) {}
        }
    }

    private static final int EOFFICE_LAST_COL = 17;

    private static final int EOFFICE_COL_A_EXTRA_WIDTH = 800;

    private static final String[] EOFFICE_HEADERS = {
            "OrderID#", "Tên KH", "SĐT KH", "Số tiền", "Giảm giá", "VAT", "Tổng cuối",
            "Thời gian", "Nguồn", "Mã đơn app", "Thanh toán", "Danh mục", "Tên món",
            "Đơn giá chưa thuế", "% Giảm", "SL", "Nguyên liệu", "Số lượng NL"
    };

    private static final int[] EOFFICE_COL_WIDTHS = {
            22, 20, 18, 14, 12, 10, 14, 18, 14, 20, 16, 14, 20, 18, 8, 8, 24, 12
    };

    private static final String EOFFICE_RETAIL_BUYER = "Bán cho người tiêu dùng";

    private byte[] buildExcelEOffice(List<PosOrderEOfficeDto> rows,
                                     Long fromMs, Long toMs,
                                     String storeName, String storeAddress, String storePhone) {
        SXSSFWorkbook wb = new SXSSFWorkbook(500);
        wb.setCompressTempFiles(true);

        try {
            SXSSFSheet sheet = wb.createSheet("Đơn hàng");
            sheet.setDefaultColumnWidth(18);
            for (int i = 0; i < EOFFICE_COL_WIDTHS.length; i++)
                sheet.setColumnWidth(i, EOFFICE_COL_WIDTHS[i] * 256
                        + (i == 0 ? EOFFICE_COL_A_EXTRA_WIDTH : 0));

            EOfficeStyles st = new EOfficeStyles(wb);
            List<CellRangeAddress> merges = new ArrayList<>();

            int rowNum = 0;

            Row titleRow = sheet.createRow(rowNum++);
            titleRow.setHeightInPoints(30);
            Cell tc = titleRow.createCell(0);
            tc.setCellValue("BÁO CÁO ĐƠN HÀNG POS");
            tc.setCellStyle(st.title);
            merges.add(new CellRangeAddress(0, 0, 0, EOFFICE_LAST_COL));

            Row dateRow = sheet.createRow(rowNum++);
            Cell dc = dateRow.createCell(0);
            dc.setCellValue("Khoảng thời gian: từ ngày " + fmtDate(fromMs)
                    + " đến ngày " + fmtDate(toMs));
            dc.setCellStyle(st.subtitle);
            merges.add(new CellRangeAddress(1, 1, 0, EOFFICE_LAST_COL));

            Row storeRow = sheet.createRow(rowNum++);
            storeRow.setHeightInPoints(18);
            Cell sc = storeRow.createCell(0);
            sc.setCellValue(buildStoreHeaderLine(storeName, storeAddress, storePhone));
            sc.setCellStyle(st.storeInfo);
            merges.add(new CellRangeAddress(2, 2, 0, EOFFICE_LAST_COL));

            rowNum++;

            Row hRow = sheet.createRow(rowNum++);
            hRow.setHeightInPoints(22);
            for (int i = 0; i < EOFFICE_HEADERS.length; i++) {
                Cell c = hRow.createCell(i);
                c.setCellValue(EOFFICE_HEADERS[i]);
                c.setCellStyle(st.header);
            }

            sheet.createFreezePane(0, rowNum);

            rowNum = writeEOfficeOrders(sheet, rows, rowNum, st, merges);
            writeEOfficeTotalRow(sheet, rows, rowNum, st, merges);

            for (CellRangeAddress region : merges) {
                sheet.addMergedRegionUnsafe(region);
            }

            buildEOfficeIngredientSheet(wb, rows, fromMs, toMs, st);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();

        } catch (Exception e) {
            log.error("[EXPORT] eOffice excel build error", e);
            throw new RuntimeException("Lỗi tạo file Excel: " + e.getMessage(), e);
        } finally {
            try { wb.dispose(); } catch (Exception ignore) {}
            try { wb.close(); } catch (Exception ignore) {}
        }
    }

    private int writeEOfficeOrders(SXSSFSheet sheet, List<PosOrderEOfficeDto> rows, int rowNum,
                                   EOfficeStyles st, List<CellRangeAddress> merges) {

        Map<Long, List<PosOrderEOfficeDto>> byOrder = rows.stream()
                .collect(Collectors.groupingBy(PosOrderEOfficeDto::orderId,
                        LinkedHashMap::new, Collectors.toList()));

        for (var orderEntry : byOrder.entrySet()) {
            List<PosOrderEOfficeDto> ingRows = orderEntry.getValue();
            PosOrderEOfficeDto of = ingRows.get(0);
            int orderStartRow = rowNum;
            boolean retailBuyer = !of.hasCustomerInfo();
            double[] orderTotals = computeOrderTotals(ingRows);

            List<List<PosOrderEOfficeDto>> itemGroups = groupByEOfficeItem(ingRows);
            int itemIndex = 0;

            for (List<PosOrderEOfficeDto> itemIngRows : itemGroups) {
                PosOrderEOfficeDto itemFirst = itemIngRows.get(0);
                int itemStartRow = rowNum;

                List<PosOrderEOfficeDto> plainIngs = itemIngRows.stream()
                        .filter(PosOrderEOfficeDto::hasIngredient)
                        .filter(x -> !x.isAddonIngredient())
                        .collect(Collectors.toList());
                List<PosOrderEOfficeDto> addonIngs = itemIngRows.stream()
                        .filter(PosOrderEOfficeDto::hasIngredient)
                        .filter(PosOrderEOfficeDto::isAddonIngredient)
                        .collect(Collectors.toList());

                int mainRows = Math.max(1, plainIngs.size());
                int rowsForItem = mainRows + addonIngs.size();

                for (int ii = 0; ii < rowsForItem; ii++) {
                    Row row = sheet.createRow(rowNum++);
                    row.setHeightInPoints(16);

                    if (ii == 0 && itemIndex == 0) {
                        setL(row, 0, of.orderCode(), st.data);
                        if (retailBuyer) {
                            setL(row, 1, EOFFICE_RETAIL_BUYER, st.data);
                            row.createCell(2).setCellStyle(st.data);
                        } else {
                            setL(row, 1, nullDash(of.customerName()), st.data);
                            setL(row, 2, nullDash(of.customerPhone()), st.data);
                        }
                        setN(row, 3, orderTotals[0], st.num);
                        setN(row, 4, of.getDiscount(), st.num);
                        setN(row, 5, orderTotals[1], st.num);
                        setN(row, 6, of.getFinalAmountValue(), st.num);
                        setL(row, 7, fmtDateTime(of.createdAt()), st.data);
                        setL(row, 8, srcLabel(of.orderSource()), st.data);
                        setL(row, 9, appOrderCodeLabel(of.orderSource(), of.appOrderCode()), st.data);
                        setL(row, 10, pmLabel(of.paymentMethod()), st.data);
                    }

                    if (ii >= mainRows) {
                        PosOrderEOfficeDto ad = addonIngs.get(ii - mainRows);
                        setL(row, 11, "Addon", st.data);
                        setL(row, 12, "Addon: " + nvl(ad.ingredientName()), st.data);
                        setN(row, 13, ad.addonLine().unitNoTax().doubleValue(), st.num);
                        setL(row, 14, "-", st.data);
                        setN(row, 15, ad.ingredientSelectedCount() != null
                                ? ad.ingredientSelectedCount() : 0, st.num);
                    } else if (ii == 0 && itemFirst.hasItem()) {
                        double pct = itemFirst.discountPercent() != null
                                ? itemFirst.discountPercent().doubleValue() : 0;
                        setL(row, 11, nvl(itemFirst.categoryName()), st.data);
                        setL(row, 12, nvl(itemFirst.productName()), st.data);
                        setN(row, 13, itemFirst.itemLine().unitNoTax().doubleValue(), st.num);
                        setL(row, 14, (int) pct + "%", st.data);
                        setN(row, 15, itemFirst.quantity() != null ? itemFirst.quantity() : 0, st.num);
                    }

                    PosOrderEOfficeDto ingRow = (ii >= mainRows)
                            ? addonIngs.get(ii - mainRows)
                            : (ii < plainIngs.size() ? plainIngs.get(ii) : null);
                    if (ingRow != null) {
                        setL(row, 16, nvl(ingRow.ingredientName()), st.data);
                        setN(row, 17, truncate3(ingRow.ingredientQty()), st.numDec);
                    }
                }

                if (mainRows > 1)
                    for (int col = 11; col <= 15; col++)
                        merges.add(new CellRangeAddress(
                                itemStartRow, itemStartRow + mainRows - 1, col, col));

                itemIndex++;
            }

            int orderEndRow = rowNum - 1;

            if (retailBuyer)
                merges.add(new CellRangeAddress(orderStartRow, orderEndRow, 1, 2));

            if (orderEndRow > orderStartRow)
                for (int col = 0; col <= 10; col++) {
                    if (retailBuyer && (col == 1 || col == 2)) continue;
                    merges.add(new CellRangeAddress(orderStartRow, orderEndRow, col, col));
                }
        }
        return rowNum;
    }

    private int writeEOfficeTotalRow(SXSSFSheet sheet, List<PosOrderEOfficeDto> rows, int rowNum,
                                     EOfficeStyles st, List<CellRangeAddress> merges) {

        Map<Long, List<PosOrderEOfficeDto>> byOrder = rows.stream()
                .filter(r -> r.orderId() != null)
                .collect(Collectors.groupingBy(PosOrderEOfficeDto::orderId,
                        LinkedHashMap::new, Collectors.toList()));

        double sumNet = 0, sumDiscount = 0, sumVat = 0, sumFinal = 0;
        for (List<PosOrderEOfficeDto> orderRows : byOrder.values()) {
            double[] totals = computeOrderTotals(orderRows);
            sumNet      += totals[0];
            sumVat      += totals[1];
            sumDiscount += orderRows.get(0).getDiscount();
            sumFinal    += orderRows.get(0).getFinalAmountValue();
        }

        Row row = sheet.createRow(rowNum++);
        row.setHeightInPoints(24);

        for (int c = 0; c <= EOFFICE_LAST_COL; c++) {
            Cell cell = row.createCell(c);
            cell.setCellStyle((c >= 3 && c <= 6) ? st.totalNum : st.total);
        }

        row.getCell(0).setCellValue("TỔNG CỘNG — " + byOrder.size() + " đơn hàng");
        row.getCell(3).setCellValue(sumNet);
        row.getCell(4).setCellValue(sumDiscount);
        row.getCell(5).setCellValue(sumVat);
        row.getCell(6).setCellValue(sumFinal);

        merges.add(new CellRangeAddress(row.getRowNum(), row.getRowNum(), 0, 2));

        return rowNum;
    }

    private double[] computeOrderTotals(List<PosOrderEOfficeDto> orderRows) {
        double net = 0, vat = 0;
        Set<Long> countedItems = new HashSet<>();

        for (PosOrderEOfficeDto r : orderRows) {
            if (r.hasItem() && r.orderItemId() != null && countedItems.add(r.orderItemId())) {
                var line = r.itemLine();
                net += line.amountNoTax().doubleValue();
                vat += line.taxAmount().doubleValue();
            }
            if (r.isAddonIngredient()) {
                var line = r.addonLine();
                net += line.amountNoTax().doubleValue();
                vat += line.taxAmount().doubleValue();
            }
        }
        return new double[]{net, vat};
    }

    private void buildEOfficeIngredientSheet(SXSSFWorkbook wb, List<PosOrderEOfficeDto> rows,
                                             Long fromMs, Long toMs, EOfficeStyles st) {
        SXSSFSheet sheet = wb.createSheet("Nguyên liệu");
        sheet.setColumnWidth(0, 8 * 256);
        sheet.setColumnWidth(1, 42 * 256);
        sheet.setColumnWidth(2, 16 * 256);

        List<CellRangeAddress> merges = new ArrayList<>();
        int rowNum = 0;

        Row titleRow = sheet.createRow(rowNum++);
        titleRow.setHeightInPoints(30);
        Cell tc = titleRow.createCell(0);
        tc.setCellValue("BÁO CÁO NGUYÊN LIỆU POS");
        tc.setCellStyle(st.title);
        merges.add(new CellRangeAddress(0, 0, 0, 2));

        Row dateRow = sheet.createRow(rowNum++);
        Cell dc = dateRow.createCell(0);
        dc.setCellValue("Khoảng thời gian: từ ngày " + fmtDate(fromMs)
                + " đến ngày " + fmtDate(toMs));
        dc.setCellStyle(st.subtitle);
        merges.add(new CellRangeAddress(1, 1, 0, 2));

        rowNum++;

        Row hRow = sheet.createRow(rowNum++);
        hRow.setHeightInPoints(22);
        String[] headers = {"STT", "Tên nguyên liệu", "Số lượng"};
        for (int i = 0; i < headers.length; i++) {
            Cell c = hRow.createCell(i);
            c.setCellValue(headers[i]);
            c.setCellStyle(st.header);
        }

        sheet.createFreezePane(0, rowNum);

        Map<String, BigDecimal> totals = new HashMap<>();
        for (PosOrderEOfficeDto r : rows) {
            if (!r.hasIngredient()) continue;
            String name = r.ingredientName().trim();
            if (name.isEmpty()) continue;
            totals.merge(name,
                    r.ingredientQty() != null ? r.ingredientQty() : BigDecimal.ZERO,
                    BigDecimal::add);
        }

        Collator collator = Collator.getInstance(Locale.forLanguageTag("vi-VN"));
        List<Map.Entry<String, BigDecimal>> sorted = new ArrayList<>(totals.entrySet());
        sorted.sort((a, b) -> collator.compare(a.getKey(), b.getKey()));

        int stt = 1;
        for (Map.Entry<String, BigDecimal> e : sorted) {
            Row row = sheet.createRow(rowNum++);
            row.setHeightInPoints(16);
            setN(row, 0, stt++, st.num);
            setL(row, 1, e.getKey(), st.data);
            setN(row, 2, truncate3(e.getValue()), st.numDec);
        }

        for (CellRangeAddress region : merges) {
            sheet.addMergedRegionUnsafe(region);
        }
    }

    private List<List<PosOrderEOfficeDto>> groupByEOfficeItem(List<PosOrderEOfficeDto> rows) {
        List<List<PosOrderEOfficeDto>> groups = new ArrayList<>();
        List<PosOrderEOfficeDto> current = new ArrayList<>();
        Long lastItemId = null;
        for (PosOrderEOfficeDto r : rows) {
            Long itemId = r.orderItemId();
            if (!Objects.equals(itemId, lastItemId) && lastItemId != null) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(r);
            lastItemId = itemId;
        }
        if (!current.isEmpty()) groups.add(current);
        return groups;
    }

    private String buildStoreHeaderLine(String name, String address, String phone) {
        StringBuilder sb = new StringBuilder("Cửa hàng: ").append(nvl(name));
        if (address != null && !address.isBlank()) sb.append(" — ").append(address.trim());
        if (phone != null && !phone.isBlank())     sb.append(" — ĐT: ").append(phone.trim());
        return sb.toString();
    }

    // ── writeAllStores ────────────────────────────────────────────

    private int writeAllStores(SXSSFSheet sheet, List<PosOrderExportDto> rows, int rowNum,
                               Styles st, List<CellRangeAddress> merges) {

        Map<Long, List<PosOrderExportDto>> byStore = rows.stream()
                .collect(Collectors.groupingBy(PosOrderExportDto::storeId,
                        LinkedHashMap::new, Collectors.toList()));

        for (var storeEntry : byStore.entrySet()) {
            int storeStartRow = rowNum;
            List<PosOrderExportDto> storeRows = storeEntry.getValue();
            PosOrderExportDto sf0 = storeRows.get(0);
            String storeLabel = buildStoreLabel(sf0.storeName(), sf0.storeAddress(), sf0.storePhone());

            Map<Long, List<PosOrderExportDto>> byShift = storeRows.stream()
                    .collect(Collectors.groupingBy(PosOrderExportDto::shiftId,
                            LinkedHashMap::new, Collectors.toList()));

            for (var shiftEntry : byShift.entrySet()) {
                List<PosOrderExportDto> shiftRows = shiftEntry.getValue();
                PosOrderExportDto shf = shiftRows.get(0);
                String shiftLabel = buildShiftLabel(shf.shiftId(), shf.shiftStaffName(),
                        shf.shiftOpenTime(), shf.shiftCloseTime());
                int shiftStartRow = rowNum;

                Map<Long, List<PosOrderExportDto>> byOrder = shiftRows.stream()
                        .collect(Collectors.groupingBy(PosOrderExportDto::orderId,
                                LinkedHashMap::new, Collectors.toList()));

                for (var orderEntry : byOrder.entrySet()) {
                    List<PosOrderExportDto> ingRows = orderEntry.getValue();
                    PosOrderExportDto of = ingRows.get(0);
                    int orderStartRow = rowNum;

                    List<List<PosOrderExportDto>> itemGroups = groupByItem(ingRows);
                    int itemIndex = 0;

                    for (List<PosOrderExportDto> itemIngRows : itemGroups) {
                        PosOrderExportDto itemFirst = itemIngRows.get(0);
                        int itemStartRow = rowNum;

                        // ADDON: nguyên liệu thường xếp TRƯỚC, addon xếp SAU.
                        // Dòng addon KHÔNG bị merge vào ô giá của món — mỗi addon
                        // hiển thị giá gốc / giá bán riêng của chính nó.
                        List<PosOrderExportDto> plainIngs = itemIngRows.stream()
                                .filter(PosOrderExportDto::hasIngredient)
                                .filter(x -> !x.isAddonIngredient())
                                .collect(Collectors.toList());
                        List<PosOrderExportDto> addonIngs = itemIngRows.stream()
                                .filter(PosOrderExportDto::hasIngredient)
                                .filter(PosOrderExportDto::isAddonIngredient)
                                .collect(Collectors.toList());

                        // số dòng dành cho món chính (phần được merge)
                        int mainRows = Math.max(1, plainIngs.size());
                        int rowsForItem = mainRows + addonIngs.size();

                        for (int ii = 0; ii < rowsForItem; ii++) {
                            Row row = sheet.createRow(rowNum++);
                            row.setHeightInPoints(16);

                            // Col 0: Store
                            Cell c0 = row.createCell(0);
                            c0.setCellStyle(st.store);
                            if (ii == 0 && itemIndex == 0) c0.setCellValue(storeLabel);

                            // Col 1: Shift
                            Cell c1 = row.createCell(1);
                            c1.setCellStyle(st.shift);
                            if (ii == 0 && itemIndex == 0) c1.setCellValue(shiftLabel);

                            // Col 2–12: Order (đã thêm "Mã đơn app" ở col 11).
                            if (ii == 0 && itemIndex == 0) {
                                setL(row, 2,  of.orderCode(), st.data);
                                setL(row, 3,  nullDash(of.customerName()), st.data);
                                setL(row, 4,  nullDash(of.customerPhone()), st.data);
                                setN(row, 5,  of.totalAmount().doubleValue(), st.num);
                                setN(row, 6,  of.getDiscount(), st.num);
                                setN(row, 7,  of.getVat(), st.num);
                                setN(row, 8,  of.finalAmount().doubleValue(), st.num);
                                setL(row, 9,  fmtDateTime(of.createdAt()), st.data);
                                setL(row, 10, srcLabel(of.orderSource()), st.data);
                                setL(row, 11, appOrderCodeLabel(of.orderSource(), of.appOrderCode()), st.data);
                                setL(row, 12, pmLabel(of.paymentMethod()), st.data);
                            }

                            // Col 13–18: Item / Addon
                            if (ii >= mainRows) {
                                // Dòng ADDON — giá của chính addon, không merge
                                PosOrderExportDto ad = addonIngs.get(ii - mainRows);
                                double aGross = ad.ingredientAddonPrice() != null
                                        ? ad.ingredientAddonPrice().doubleValue() : 0;
                                double aNet = ad.addonNetOrGross() != null
                                        ? ad.addonNetOrGross().doubleValue() : 0;
                                setL(row, 13, "Addon", st.data);
                                setL(row, 14, "Addon: " + nvl(ad.ingredientName()), st.data);
                                setN(row, 15, aGross, st.num);
                                setN(row, 16, aNet, st.num);
                                setL(row, 17, "-", st.data);
                                setN(row, 18, ad.ingredientSelectedCount() != null
                                        ? ad.ingredientSelectedCount() : 0, st.num);
                            } else if (ii == 0 && itemFirst.hasItem()) {
                                double baseP = itemFirst.basePrice() != null ? itemFirst.basePrice().doubleValue() : 0;
                                double price = itemFirst.finalUnitPrice() != null ? itemFirst.finalUnitPrice().doubleValue() : 0;
                                double pct   = itemFirst.discountPercent() != null ? itemFirst.discountPercent().doubleValue() : 0;
                                setL(row, 13, nvl(itemFirst.categoryName()), st.data);
                                setL(row, 14, nvl(itemFirst.productName()), st.data);
                                setN(row, 15, baseP, st.num);
                                setN(row, 16, price, st.num);
                                setL(row, 17, (int) pct + "%", st.data);
                                setN(row, 18, itemFirst.quantity() != null ? itemFirst.quantity() : 0, st.num);
                            }

                            // Col 19–20: Ingredient
                            PosOrderExportDto ingRow = (ii >= mainRows)
                                    ? addonIngs.get(ii - mainRows)
                                    : (ii < plainIngs.size() ? plainIngs.get(ii) : null);
                            if (ingRow != null) {
                                setL(row, 19, nvl(ingRow.ingredientName()), st.data);
                                setN(row, 20, truncate3(ingRow.ingredientQty()), st.numDec);
                            }
                        }

                        // Chỉ merge ô giá món trên phần dòng của MÓN CHÍNH,
                        // các dòng addon phía dưới giữ giá riêng.
                        if (mainRows > 1)
                            for (int col = 13; col <= 18; col++)
                                merges.add(new CellRangeAddress(
                                        itemStartRow, itemStartRow + mainRows - 1, col, col));

                        itemIndex++;
                    }

                    if (rowNum - 1 > orderStartRow)
                        for (int col = 2; col <= 12; col++)
                            merges.add(new CellRangeAddress(orderStartRow, rowNum - 1, col, col));
                }

                if (rowNum - 1 > shiftStartRow)
                    merges.add(new CellRangeAddress(shiftStartRow, rowNum - 1, 1, 1));
            }

            if (rowNum - 1 > storeStartRow)
                merges.add(new CellRangeAddress(storeStartRow, rowNum - 1, 0, 0));
        }
        return rowNum;
    }

    // ── writeSingleStore ──────────────────────────────────────────

    private int writeSingleStore(SXSSFSheet sheet, List<PosOrderExportDto> rows, int rowNum,
                                 Styles st, List<CellRangeAddress> merges) {

        Map<Long, List<PosOrderExportDto>> byShift = rows.stream()
                .collect(Collectors.groupingBy(PosOrderExportDto::shiftId,
                        LinkedHashMap::new, Collectors.toList()));

        for (var shiftEntry : byShift.entrySet()) {
            List<PosOrderExportDto> shiftRows = shiftEntry.getValue();
            PosOrderExportDto shf = shiftRows.get(0);
            String shiftLabel = buildShiftLabel(shf.shiftId(), shf.shiftStaffName(),
                    shf.shiftOpenTime(), shf.shiftCloseTime());
            int shiftStartRow = rowNum;

            Map<Long, List<PosOrderExportDto>> byOrder = shiftRows.stream()
                    .collect(Collectors.groupingBy(PosOrderExportDto::orderId,
                            LinkedHashMap::new, Collectors.toList()));

            for (var orderEntry : byOrder.entrySet()) {
                List<PosOrderExportDto> ingRows = orderEntry.getValue();
                PosOrderExportDto of = ingRows.get(0);
                int orderStartRow = rowNum;

                List<List<PosOrderExportDto>> itemGroups = groupByItem(ingRows);
                int itemIndex = 0;

                for (List<PosOrderExportDto> itemIngRows : itemGroups) {
                    PosOrderExportDto itemFirst = itemIngRows.get(0);
                    int itemStartRow = rowNum;

                    // ADDON: nguyên liệu thường xếp TRƯỚC, addon xếp SAU.
                    // Dòng addon KHÔNG bị merge vào ô giá của món.
                    List<PosOrderExportDto> plainIngs = itemIngRows.stream()
                            .filter(PosOrderExportDto::hasIngredient)
                            .filter(x -> !x.isAddonIngredient())
                            .collect(Collectors.toList());
                    List<PosOrderExportDto> addonIngs = itemIngRows.stream()
                            .filter(PosOrderExportDto::hasIngredient)
                            .filter(PosOrderExportDto::isAddonIngredient)
                            .collect(Collectors.toList());

                    int mainRows = Math.max(1, plainIngs.size());
                    int rowsForItem = mainRows + addonIngs.size();

                    for (int ii = 0; ii < rowsForItem; ii++) {
                        Row row = sheet.createRow(rowNum++);
                        row.setHeightInPoints(16);

                        // Col 0: Shift
                        Cell c0 = row.createCell(0);
                        c0.setCellStyle(st.shift);
                        if (ii == 0 && itemIndex == 0) c0.setCellValue(shiftLabel);

                        // Col 1–11: Order (đã thêm "Mã đơn app" ở col 10).
                        if (ii == 0 && itemIndex == 0) {
                            setL(row, 1,  of.orderCode(), st.data);
                            setL(row, 2,  nullDash(of.customerName()), st.data);
                            setL(row, 3,  nullDash(of.customerPhone()), st.data);
                            setN(row, 4,  of.totalAmount().doubleValue(), st.num);
                            setN(row, 5,  of.getDiscount(), st.num);
                            setN(row, 6,  of.getVat(), st.num);
                            setN(row, 7,  of.finalAmount().doubleValue(), st.num);
                            setL(row, 8,  fmtDateTime(of.createdAt()), st.data);
                            setL(row, 9,  srcLabel(of.orderSource()), st.data);
                            setL(row, 10, appOrderCodeLabel(of.orderSource(), of.appOrderCode()), st.data);
                            setL(row, 11, pmLabel(of.paymentMethod()), st.data);
                        }

                        // Col 12–17: Item / Addon
                        if (ii >= mainRows) {
                            // Dòng ADDON — giá của chính addon, không merge
                            PosOrderExportDto ad = addonIngs.get(ii - mainRows);
                            double aGross = ad.ingredientAddonPrice() != null
                                    ? ad.ingredientAddonPrice().doubleValue() : 0;
                            double aNet = ad.addonNetOrGross() != null
                                    ? ad.addonNetOrGross().doubleValue() : 0;
                            setL(row, 12, "Addon", st.data);
                            setL(row, 13, "Addon: " + nvl(ad.ingredientName()), st.data);
                            setN(row, 14, aGross, st.num);
                            setN(row, 15, aNet, st.num);
                            setL(row, 16, "-", st.data);
                            setN(row, 17, ad.ingredientSelectedCount() != null
                                    ? ad.ingredientSelectedCount() : 0, st.num);
                        } else if (ii == 0 && itemFirst.hasItem()) {
                            double baseP = itemFirst.basePrice() != null ? itemFirst.basePrice().doubleValue() : 0;
                            double price = itemFirst.finalUnitPrice() != null ? itemFirst.finalUnitPrice().doubleValue() : 0;
                            double pct   = itemFirst.discountPercent() != null ? itemFirst.discountPercent().doubleValue() : 0;
                            setL(row, 12, nvl(itemFirst.categoryName()), st.data);
                            setL(row, 13, nvl(itemFirst.productName()), st.data);
                            setN(row, 14, baseP, st.num);
                            setN(row, 15, price, st.num);
                            setL(row, 16, (int) pct + "%", st.data);
                            setN(row, 17, itemFirst.quantity() != null ? itemFirst.quantity() : 0, st.num);
                        }

                        // Col 18–19: Ingredient
                        PosOrderExportDto ingRow = (ii >= mainRows)
                                ? addonIngs.get(ii - mainRows)
                                : (ii < plainIngs.size() ? plainIngs.get(ii) : null);
                        if (ingRow != null) {
                            setL(row, 18, nvl(ingRow.ingredientName()), st.data);
                            setN(row, 19, truncate3(ingRow.ingredientQty()), st.numDec);
                        }
                    }

                    // Chỉ merge ô giá món trên phần dòng của MÓN CHÍNH
                    if (mainRows > 1)
                        for (int col = 12; col <= 17; col++)
                            merges.add(new CellRangeAddress(
                                    itemStartRow, itemStartRow + mainRows - 1, col, col));

                    itemIndex++;
                }

                if (rowNum - 1 > orderStartRow)
                    for (int col = 1; col <= 11; col++)
                        merges.add(new CellRangeAddress(orderStartRow, rowNum - 1, col, col));
            }

            if (rowNum - 1 > shiftStartRow)
                merges.add(new CellRangeAddress(shiftStartRow, rowNum - 1, 0, 0));
        }
        return rowNum;
    }

    // ── Styles ────────────────────────────────────────────────────

    private static class EOfficeStyles {
        final CellStyle title, subtitle, storeInfo, header, data, num, numDec, total, totalNum;

        private static final byte[] WHITE    = {(byte)255,(byte)255,(byte)255};
        private static final byte[] BG_DATA  = {(byte)239,(byte)246,(byte)255};
        private static final byte[] GREY     = {(byte)209,(byte)213,(byte)219};
        private static final byte[] NAVY     = {(byte)30,(byte)64,(byte)175};
        private static final byte[] BLUE     = {(byte)37,(byte)99,(byte)235};

        EOfficeStyles(SXSSFWorkbook wb) {
            title     = mkTitle(wb);
            subtitle  = mkSubtitle(wb);
            storeInfo = mkStoreInfo(wb);
            header    = mkHeader(wb);
            data      = mkData(wb);
            num       = mkNum(wb, "#,##0");
            numDec    = mkNum(wb, "#,##0.###");
            total     = mkTotal(wb, HorizontalAlignment.LEFT, null);
            totalNum  = mkTotal(wb, HorizontalAlignment.RIGHT, "#,##0");
        }

        private static XSSFCellStyle newStyle(SXSSFWorkbook wb) {
            return (XSSFCellStyle) wb.createCellStyle();
        }

        private static XSSFFont newFont(SXSSFWorkbook wb, boolean bold, short size, byte[] color) {
            XSSFFont f = (XSSFFont) wb.createFont();
            f.setBold(bold);
            f.setFontHeightInPoints(size);
            if (color != null) f.setColor(new XSSFColor(color, null));
            return f;
        }

        private static void bg(XSSFCellStyle s, byte[] rgb) {
            s.setFillForegroundColor(new XSSFColor(rgb, null));
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }

        private static void border(XSSFCellStyle s) {
            XSSFColor grey = new XSSFColor(GREY, null);
            s.setBorderTop(BorderStyle.THIN);    s.setTopBorderColor(grey);
            s.setBorderBottom(BorderStyle.THIN); s.setBottomBorderColor(grey);
            s.setBorderLeft(BorderStyle.THIN);   s.setLeftBorderColor(grey);
            s.setBorderRight(BorderStyle.THIN);  s.setRightBorderColor(grey);
        }

        private static CellStyle mkTitle(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)16, WHITE));
            s.setAlignment(HorizontalAlignment.CENTER);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, NAVY);
            return s;
        }

        private static CellStyle mkSubtitle(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            XSSFFont f = newFont(wb, false, (short)10, null);
            f.setItalic(true);
            s.setFont(f);
            s.setAlignment(HorizontalAlignment.LEFT);
            return s;
        }

        private static CellStyle mkStoreInfo(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)11, null));
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            return s;
        }

        private static CellStyle mkHeader(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)11, WHITE));
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, BLUE);
            s.setWrapText(true);
            border(s);
            return s;
        }

        private static CellStyle mkData(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, BG_DATA);
            border(s);
            return s;
        }

        private static CellStyle mkNum(SXSSFWorkbook wb, String fmt) {
            XSSFCellStyle s = newStyle(wb);
            s.setDataFormat(wb.createDataFormat().getFormat(fmt));
            s.setAlignment(HorizontalAlignment.RIGHT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, BG_DATA);
            border(s);
            return s;
        }

        private static CellStyle mkTotal(SXSSFWorkbook wb, HorizontalAlignment align, String fmt) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)11, WHITE));
            if (fmt != null) s.setDataFormat(wb.createDataFormat().getFormat(fmt));
            s.setAlignment(align);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, NAVY);
            border(s);
            return s;
        }
    }

    private static class Styles {
        final CellStyle title, subtitle, header, store, shift, data, num, numDec;

        private static final byte[] WHITE   = {(byte)255,(byte)255,(byte)255};
        private static final byte[] BG_DATA = {(byte)239,(byte)246,(byte)255};
        private static final byte[] GREY    = {(byte)209,(byte)213,(byte)219};

        Styles(SXSSFWorkbook wb) {
            title   = mkTitle(wb);
            subtitle= mkSubtitle(wb);
            header  = mkHeader(wb);
            store   = mkStore(wb);
            shift   = mkShift(wb);
            data    = mkData(wb);
            num     = mkNum(wb, "#,##0");
            // FIX: ### thay vì ## → hiển thị tối đa 3 chữ số, bỏ trailing zero
            // 1.000 → "1"  |  1.500 → "1.5"  |  0.896 → "0.896"
            numDec  = mkNum(wb, "#,##0.###");
        }

        private static XSSFCellStyle newStyle(SXSSFWorkbook wb) {
            return (XSSFCellStyle) wb.createCellStyle();
        }

        private static XSSFFont newFont(SXSSFWorkbook wb, boolean bold, short size, byte[] color) {
            XSSFFont f = (XSSFFont) wb.createFont();
            f.setBold(bold);
            f.setFontHeightInPoints(size);
            if (color != null) f.setColor(new XSSFColor(color, null));
            return f;
        }

        private static void bg(XSSFCellStyle s, byte[] rgb) {
            s.setFillForegroundColor(new XSSFColor(rgb, null));
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }

        private static void border(XSSFCellStyle s) {
            XSSFColor grey = new XSSFColor(GREY, null);
            s.setBorderTop(BorderStyle.THIN);    s.setTopBorderColor(grey);
            s.setBorderBottom(BorderStyle.THIN); s.setBottomBorderColor(grey);
            s.setBorderLeft(BorderStyle.THIN);   s.setLeftBorderColor(grey);
            s.setBorderRight(BorderStyle.THIN);  s.setRightBorderColor(grey);
        }

        private static CellStyle mkTitle(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)16, WHITE));
            s.setAlignment(HorizontalAlignment.CENTER);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, new byte[]{(byte)30,(byte)64,(byte)175});
            return s;
        }

        private static CellStyle mkSubtitle(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            XSSFFont f = newFont(wb, false, (short)10, null);
            f.setItalic(true);
            s.setFont(f);
            s.setAlignment(HorizontalAlignment.LEFT);
            return s;
        }

        private static CellStyle mkHeader(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)11, WHITE));
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, new byte[]{(byte)37,(byte)99,(byte)235});
            s.setWrapText(true);
            border(s);
            return s;
        }

        private static CellStyle mkStore(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)10, WHITE));
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.TOP);
            bg(s, new byte[]{(byte)15,(byte)23,(byte)100});
            s.setWrapText(true);
            border(s);
            return s;
        }

        private static CellStyle mkShift(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setFont(newFont(wb, true, (short)10, WHITE));
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.TOP);
            bg(s, new byte[]{(byte)30,(byte)64,(byte)175});
            s.setWrapText(true);
            border(s);
            return s;
        }

        private static CellStyle mkData(SXSSFWorkbook wb) {
            XSSFCellStyle s = newStyle(wb);
            s.setAlignment(HorizontalAlignment.LEFT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, BG_DATA);
            border(s);
            return s;
        }

        private static CellStyle mkNum(SXSSFWorkbook wb, String fmt) {
            XSSFCellStyle s = newStyle(wb);
            s.setDataFormat(wb.createDataFormat().getFormat(fmt));
            s.setAlignment(HorizontalAlignment.RIGHT);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            bg(s, BG_DATA);
            border(s);
            return s;
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    /**
     * Cắt xuống 3 chữ số sau dấu phẩy — KHÔNG làm tròn (dùng FLOOR).
     * Kết hợp với Excel format "#,##0.###" sẽ bỏ trailing zeros tự động:
     *   1.0000  → 1.000 → Excel hiển thị "1"
     *   1.5000  → 1.500 → Excel hiển thị "1.5"
     *   0.8960  → 0.896 → Excel hiển thị "0.896"
     *   1.5353  → 1.535 → Excel hiển thị "1.535"
     */
    private static double truncate3(BigDecimal bd) {
        if (bd == null) return 0;
        return bd.setScale(3, RoundingMode.FLOOR).doubleValue();
    }

    private List<List<PosOrderExportDto>> groupByItem(List<PosOrderExportDto> rows) {
        List<List<PosOrderExportDto>> groups = new ArrayList<>();
        List<PosOrderExportDto> current = new ArrayList<>();
        Long lastItemId = null;
        for (PosOrderExportDto r : rows) {
            Long itemId = r.orderItemId();
            if (!Objects.equals(itemId, lastItemId) && lastItemId != null) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(r);
            lastItemId = itemId;
        }
        if (!current.isEmpty()) groups.add(current);
        return groups;
    }

    private String buildStoreLabel(String name, String address, String phone) {
        StringBuilder sb = new StringBuilder(nvl(name));
        if (address != null && !address.isBlank()) sb.append("\n").append(address);
        if (phone   != null && !phone.isBlank())   sb.append("\n").append(phone);
        return sb.toString();
    }

    private String buildShiftLabel(Long id, String staffName, Long openTime, Long closeTime) {
        String open  = openTime  != null ? fmtDateTime(openTime)  : "?";
        String close = closeTime != null ? fmtDateTime(closeTime) : "Đang mở";
        return "SHIFT#" + id + " - " + nvl(staffName) + "\n" + open + " – " + close;
    }

    private String fmtDateTime(Long ms) {
        if (ms == null) return "";
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), VN_ZONE).format(DT_FMT);
    }

    private String fmtDate(Long ms) {
        if (ms == null) return "";
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), VN_ZONE).format(DATE_ONLY);
    }

    private String srcLabel(String s) {
        if (s == null) return "Take Away";
        return switch (s) {
            case "SHOPEE_FOOD" -> "ShopeeFood";
            case "GRAB_FOOD"   -> "GrabFood";
            case "XANH_SM"     -> "Xanh SM";
            case "DINE_IN"     -> "Dine In";
            default            -> "Take Away";
        };
    }

    /**
     * Mã đơn hiển thị trên app sàn (ShopeeFood/GrabFood/Xanh SM).
     * Chỉ trả về giá trị cho các nguồn app, còn Take Away / Dine In để rỗng
     * vì không có mã đơn app.
     */
    private String appOrderCodeLabel(String source, String appOrderCode) {
        if (source == null || appOrderCode == null || appOrderCode.isBlank()) return "";
        return switch (source) {
            case "SHOPEE_FOOD", "GRAB_FOOD", "XANH_SM" -> appOrderCode;
            default -> "";
        };
    }

    private String pmLabel(String m) {
        if (m == null) return "Tiền mặt";
        return switch (m) {
            case "CASH"                     -> "Tiền mặt";
            case "BANK_TRANSFER","TRANSFER" -> "Chuyển khoản";
            case "MOMO"                     -> "MoMo";
            case "VNPAY"                    -> "VNPay";
            case "ZALOPAY"                  -> "ZaloPay";
            default                         -> m;
        };
    }

    private String nullDash(String s) { return (s != null && !s.isBlank()) ? s : "-"; }
    private String nvl(String s)      { return s != null ? s : ""; }

    private void setL(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value != null ? value : "");
        c.setCellStyle(style);
    }

    private void setN(Row row, int col, double value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value);
        c.setCellStyle(style);
    }

    private void setN(Row row, int col, int value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value);
        c.setCellStyle(style);
    }
}