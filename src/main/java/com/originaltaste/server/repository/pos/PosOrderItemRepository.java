package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.entity.pos.PosOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PosOrderItemRepository extends JpaRepository<PosOrderItem, Long> {
    List<PosOrderItem> findByOrder(PosOrder order);
}
