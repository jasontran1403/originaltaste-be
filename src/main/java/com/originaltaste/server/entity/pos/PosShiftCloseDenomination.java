package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "pos_shift_close_denomination")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosShiftCloseDenomination {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shift_id", nullable = false)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private PosShift shift;

    @Column(nullable = false)
    private Integer denomination;

    @Column(nullable = false)
    private Integer quantity;

    // ─── Superseded khi ca được mở lại ─────────────────────────
    @Column(name = "is_superseded", nullable = false)
    @Builder.Default
    private Boolean isSuperseded = false;

    @Column(name = "superseded_at")
    private Long supersededAt;
}