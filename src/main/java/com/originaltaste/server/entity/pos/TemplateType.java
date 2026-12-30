package com.originaltaste.server.entity.pos;

/**
 * Loại mẫu dòng hóa đơn combo (Phase 6.1).
 */
public enum TemplateType {
    /** 1 member duy nhất. Mặc định khi tạo nguyên liệu POS. */
    SINGLE,

    /** N member gộp thành 1 dòng HĐ với tên template. */
    GROUP,

    /** N member thành N dòng HĐ riêng; mỗi NL có giá + tên override riêng. */
    POOL
}
