package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosOrderItem;
import com.originaltaste.server.entity.pos.PosOrderItemIngredient;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PosOrderItemIngredientRepository extends JpaRepository<PosOrderItemIngredient, Long> {
    List<PosOrderItemIngredient> findByOrderItem(PosOrderItem orderItem);

    // ❖ Loại ingredient của đơn COPY (isCopied=true) khỏi mọi tính toán
    //   theo ca — tránh đếm đúp usage nguyên liệu ở ca xe phụ.
    @Query("SELECT oii FROM PosOrderItemIngredient oii " +
            "WHERE oii.orderItem.order.shift.id = :shiftId " +
            "AND oii.orderItem.order.status != com.originaltaste.server.enumtype.PosOrderStatus.CANCELLED " +
            "AND oii.orderItem.order.isCopied = false")
    List<PosOrderItemIngredient> findByShiftId(@Param("shiftId") Long shiftId);

    @Query("SELECT oii FROM PosOrderItemIngredient oii " +
            "JOIN FETCH oii.orderItem oi " +
            "WHERE oi.order.shift.id = :shiftId " +
            "AND oi.order.status != com.originaltaste.server.enumtype.PosOrderStatus.CANCELLED " +
            "AND oi.order.isCopied = false")
    List<PosOrderItemIngredient> findByShiftIdFetchItem(@Param("shiftId") Long shiftId);
}