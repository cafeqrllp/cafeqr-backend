package com.restaurant.pos.accounting.repository;

import com.restaurant.pos.accounting.domain.PaymentAllocation;
import com.restaurant.pos.order.domain.PaymentType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PaymentAllocationRepository extends JpaRepository<PaymentAllocation, UUID> {

    List<PaymentAllocation> findByClientIdAndOrgIdOrderByAllocationDateDesc(UUID clientId, UUID orgId);

    List<PaymentAllocation> findByPaymentIdAndClientId(UUID paymentId, UUID clientId);

    List<PaymentAllocation> findByInvoiceIdAndClientId(UUID invoiceId, UUID clientId);

    List<PaymentAllocation> findByOrderId(UUID orderId);

    List<PaymentAllocation> findByInvoiceId(UUID invoiceId);

    List<PaymentAllocation> findByOrderIdAndIsactive(UUID orderId, String isactive);

    @Query("""
            SELECT COALESCE(SUM(pa.allocatedAmount), 0)
            FROM PaymentAllocation pa
            JOIN Payment p ON p.id = pa.paymentId
            WHERE pa.clientId = :clientId
              AND pa.creditCustomerId = :partnerId
              AND pa.invoiceId IS NULL
              AND (pa.isactive IS NULL OR UPPER(pa.isactive) != 'N')
              AND (pa.status IS NULL OR UPPER(pa.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND (p.isactive IS NULL OR UPPER(p.isactive) != 'N')
              AND (p.docStatus IS NULL OR UPPER(p.docStatus) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND p.paymentType = :paymentType
            """)
    BigDecimal sumUnallocatedByPartner(
            @Param("clientId") UUID clientId,
            @Param("partnerId") UUID partnerId,
            @Param("paymentType") PaymentType paymentType);

    @Query("""
            SELECT pa.creditCustomerId, COALESCE(SUM(pa.allocatedAmount), 0)
            FROM PaymentAllocation pa
            JOIN Payment p ON p.id = pa.paymentId
            WHERE pa.clientId = :clientId
              AND (:orgId IS NULL OR pa.orgId = :orgId)
              AND pa.invoiceId IS NULL
              AND (pa.isactive IS NULL OR UPPER(pa.isactive) != 'N')
              AND (pa.status IS NULL OR UPPER(pa.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND (p.isactive IS NULL OR UPPER(p.isactive) != 'N')
              AND (p.docStatus IS NULL OR UPPER(p.docStatus) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND p.paymentType = :paymentType
              AND pa.creditCustomerId IN :partnerIds
            GROUP BY pa.creditCustomerId
            """)
    List<Object[]> sumUnallocatedByPartnerIds(
            @Param("clientId") UUID clientId,
            @Param("orgId") UUID orgId,
            @Param("partnerIds") Collection<UUID> partnerIds,
            @Param("paymentType") PaymentType paymentType);
}
