package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosStore;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PosStoreRepository extends JpaRepository<PosStore, Long> {
    List<PosStore> findAllByOrderByIdAsc();
}

