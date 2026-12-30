package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "pos_product")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosProduct {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "sku", length = 50)
    private String sku;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "base_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal basePrice;

    @Column(name = "is_shopee_food")
    private Boolean isShopeeFood = false;

    @Column(name = "is_grab_food")
    private Boolean isGrabFood = false;

    /** Có bán trên Xanh SM Ngon không — thêm 2026-11-28. */
    @Column(name = "is_xanh_sm")
    private Boolean isXanhSm = false;

    /** Tên món hiển thị trên ShopeeFood — bắt buộc khi isShopeeFood=true. */
    @Column(name = "shopee_food_name", length = 255)
    private String shopeeFoodName;

    /** Tên món hiển thị trên GrabFood — bắt buộc khi isGrabFood=true. */
    @Column(name = "grab_food_name", length = 255)
    private String grabFoodName;

    /** Tên món hiển thị trên Xanh SM Ngon — bắt buộc khi isXanhSm=true. */
    @Column(name = "xanh_sm_name", length = 255)
    private String xanhSmName;

    @Column(name = "image_url")
    private String imageUrl;

    @Column(name = "vat_percent", nullable = false)
    @Builder.Default
    private Integer vatPercent = 0;

    @Column(name = "is_active")
    private Boolean isActive = true;

    /**
     * true = món là combo. Tự set theo danh mục khi lưu: thuộc danh mục có isCombo=true → true.
     * Combo dùng chính các nhóm biến thể của nó; mỗi lựa chọn (không phải addon) có giá
     * tính hóa đơn (PosVariantIngredient.comboPrice) để tách dòng khi xuất HĐ.
     */
    @Column(name = "is_combo")
    @Builder.Default
    private Boolean isCombo = false;

    @Column(name = "display_order", nullable = false)
    private Integer displayOrder = 0;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    /** Store mà product này thuộc về */
    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id", nullable = true)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private PosCategory category;

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private List<PosVariant> variants = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private List<PosAppMenu> appMenus = new ArrayList<>();
}