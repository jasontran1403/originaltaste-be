package com.originaltaste.server.einvoice.repository;

import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface EInvoiceStoreRepository extends JpaRepository<EInvoiceStore, Long> {

    List<EInvoiceStore> findAllByActiveTrueOrderByDisplayOrderAscIdAsc();

    List<EInvoiceStore> findAllByOrderByDisplayOrderAscIdAsc();

    Optional<EInvoiceStore> findByInvoiceSeries(String invoiceSeries);
}