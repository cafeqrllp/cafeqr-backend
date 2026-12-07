package com.restaurant.pos.order.repository;

import com.restaurant.pos.client.dto.ClientOrderStatsProjection;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID>, JpaSpecificationExecutor<Order> {

    /**
     * Per-category sales since {@code since} for POS category ordering.
     * Rows: [categoryName, SUM(quantity), SUM(lineTotal), MAX(orderDate)].
     * Counts only billed/completed, active, non-void orders.
     */
    @Query("""
            SELECT l.categoryName, SUM(l.quantity), SUM(l.lineTotal), MAX(o.orderDate)
            FROM OrderLine l JOIN l.order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND o.orderDate >= :since
              AND o.isactive = 'Y'
              AND o.orderStatus IN ('BILLED', 'COMPLETED')
              AND COALESCE(o.paymentStatus, '') <> 'VOID'
              AND o.orderNo NOT LIKE '%\\_VOID\\_%' ESCAPE '\\'
              AND l.categoryName IS NOT NULL
            GROUP BY l.categoryName
            """)
    List<Object[]> findCategorySalesStats(@Param("clientId") UUID clientId,
                                          @Param("orgId") UUID orgId,
                                          @Param("since") Instant since);

    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdOrderByCreatedAtDesc(UUID clientId);

    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdAndOrgIdOrderByCreatedAtDesc(UUID clientId, UUID orgId);

    // Use OrderType enum — Spring Data JPA handles @Enumerated(STRING) automatically
    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdAndOrderTypeOrderByCreatedAtDesc(UUID clientId, OrderType orderType);

    org.springframework.data.domain.Page<Order> findByClientIdAndOrderTypeOrderByCreatedAtDesc(UUID clientId, OrderType orderType, org.springframework.data.domain.Pageable pageable);

    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdAndOrgIdAndOrderTypeOrderByCreatedAtDesc(UUID clientId, UUID orgId, OrderType orderType);

    org.springframework.data.domain.Page<Order> findByClientIdAndOrgIdAndOrderTypeOrderByCreatedAtDesc(UUID clientId, UUID orgId, OrderType orderType, org.springframework.data.domain.Pageable pageable);

    @EntityGraph(attributePaths = "lines")
    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND o.orderType = :orderType
              AND o.isactive = 'Y'
              AND (o.orderStatus IS NULL OR UPPER(o.orderStatus) NOT IN :closedStatuses)
            ORDER BY o.orderDate DESC, o.createdAt DESC
            """)
    List<Order> findLiveOrders(@Param("clientId") UUID clientId, @Param("orgId") UUID orgId, @Param("orderType") OrderType orderType, @Param("closedStatuses") Collection<String> closedStatuses);

    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND o.orderType = :orderType
              AND o.isactive = 'Y'
              AND o.updatedAt >= :updatedAfter
            ORDER BY o.updatedAt DESC, o.orderDate DESC
            """)
    Slice<Order> findChangedOrders(@Param("clientId") UUID clientId, @Param("orgId") UUID orgId, @Param("orderType") OrderType orderType, @Param("updatedAfter") LocalDateTime updatedAfter, Pageable pageable);

    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdAndOrderStatusInOrderByCreatedAtDesc(UUID clientId, List<String> statuses);

    @EntityGraph(attributePaths = "lines")
    List<Order> findByClientIdAndOrgIdAndOrderStatusInOrderByCreatedAtDesc(UUID clientId, UUID orgId, List<String> statuses);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByIdAndClientId(UUID id, UUID clientId);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByIdAndClientIdAndOrgId(UUID id, UUID clientId, UUID orgId);

    /**
     * Tenant-scoped load that takes a row lock (SELECT ... FOR UPDATE) until the transaction ends.
     * No entity graph on purpose: lines are fetched lazily after the lock, which keeps the lock on
     * the orders row only (PostgreSQL refuses FOR UPDATE on the nullable side of an outer join).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id AND o.clientId = :clientId")
    Optional<Order> findByIdAndClientIdForUpdate(@Param("id") UUID id, @Param("clientId") UUID clientId);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByOrderNoAndClientId(String orderNo, UUID clientId);

    @EntityGraph(attributePaths = "lines")
    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND o.orderDate BETWEEN :from AND :to
            ORDER BY o.orderDate ASC
            """)
    List<Order> findByClientIdAndOrgIdAndOrderDateBetweenOrderByOrderDateAsc(@Param("clientId") UUID clientId, @Param("orgId") UUID orgId, @Param("from") java.time.Instant from, @Param("to") java.time.Instant to);

    @Query("""
            SELECT COUNT(o) > 0 FROM Order o
            WHERE o.clientId = :clientId
              AND ((:orgId IS NULL AND o.orgId IS NULL) OR o.orgId = :orgId)
              AND o.orderNo = :orderNo
            """)
    boolean existsByClientIdAndOrgIdAndOrderNo(@Param("clientId") UUID clientId, @Param("orgId") UUID orgId, @Param("orderNo") String orderNo);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findBySourceOperationIdAndClientId(String sourceOperationId, UUID clientId);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByClientIdAndOrgIdAndSourceLocalRefAndOrderStatusNot(UUID clientId, UUID orgId, String sourceLocalRef, String orderStatus);

    /**
     * Purchase orders from this vendor that already put stock in, carrying the same supplier invoice reference.
     * Voided orders are ignored, and so is {@code excludeId} (the order being received or changed).
     */
    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND o.orgId = :orgId
              AND o.vendorId = :vendorId
              AND o.orderType = :orderType
              AND LOWER(TRIM(o.reference)) = LOWER(TRIM(:reference))
              AND (o.orderStatus IS NULL OR UPPER(o.orderStatus) <> 'VOID')
              AND (o.isReceived = true OR UPPER(o.orderStatus) = 'COMPLETED')
              AND o.id <> :excludeId
            ORDER BY o.createdAt ASC
            """)
    List<Order> findReceivedPurchasesByVendorAndReference(@Param("clientId") UUID clientId,
                                                         @Param("orgId") UUID orgId,
                                                         @Param("vendorId") UUID vendorId,
                                                         @Param("orderType") OrderType orderType,
                                                         @Param("reference") String reference,
                                                         @Param("excludeId") UUID excludeId);

    org.springframework.data.domain.Page<Order> findByClientId(UUID clientId, org.springframework.data.domain.Pageable pageable);

    org.springframework.data.domain.Page<Order> findByClientIdAndOrgId(UUID clientId, UUID orgId, org.springframework.data.domain.Pageable pageable);

    org.springframework.data.domain.Page<Order> findByClientIdAndOrderStatusIn(UUID clientId, List<String> statuses, org.springframework.data.domain.Pageable pageable);

    org.springframework.data.domain.Page<Order> findByClientIdAndOrgIdAndOrderStatusIn(UUID clientId, UUID orgId, List<String> statuses, org.springframework.data.domain.Pageable pageable);

    @EntityGraph(attributePaths = "lines")
    @Query("SELECT l.order.id, COUNT(l) FROM OrderLine l WHERE l.order.id IN :orderIds GROUP BY l.order.id")
    List<Object[]> countLinesByOrderIds(@Param("orderIds") Collection<UUID> orderIds);

    @EntityGraph(attributePaths = "lines")
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdWithLines(@Param("id") UUID id);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByOrgIdAndReference(UUID orgId, String reference);

    long countByClientId(UUID clientId);

    /**
     * Fetches all revisions of an order (current + all VOID predecessors) by matching
     * on the base order number. VOID records are stored as "ORD-001_VOID_0", "ORD-001_VOID_1" etc.,
     * so we match on orderNo = :orderNo OR orderNo LIKE :orderNo_VOID_%.
     */
    @EntityGraph(attributePaths = "lines")
    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND (o.orderNo = :orderNo OR o.orderNo LIKE :voidPrefix)
            ORDER BY o.revisionNumber ASC NULLS FIRST, o.createdAt ASC
            """)
    List<Order> findAllRevisionsByOrderNo(
            @Param("clientId") UUID clientId,
            @Param("orderNo") String orderNo,
            @Param("voidPrefix") String voidPrefix);

    @EntityGraph(attributePaths = "lines")
    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND ((:orgId IS NULL AND o.orgId IS NULL) OR o.orgId = :orgId)
              AND (o.orderNo = :orderNo OR o.orderNo LIKE :voidPrefix)
            ORDER BY o.revisionNumber ASC NULLS FIRST, o.createdAt ASC
            """)
    List<Order> findAllRevisionsByOrderNoAndOrgId(
            @Param("clientId") UUID clientId,
            @Param("orgId") UUID orgId,
            @Param("orderNo") String orderNo,
            @Param("voidPrefix") String voidPrefix);

    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND o.orderNo = :orderNo
              AND o.isactive = 'Y'
              AND o.orderStatus != 'VOID'
            """)
    Optional<Order> findActiveByOrderNoAndClientIdAndOrgId(
            @Param("orderNo") String orderNo,
            @Param("clientId") UUID clientId,
            @Param("orgId") UUID orgId);

    @Query("""
            SELECT o FROM Order o
            WHERE o.clientId = :clientId
              AND o.orderNo = :orderNo
              AND o.isactive = 'Y'
              AND o.orderStatus != 'VOID'
            """)
    Optional<Order> findActiveByOrderNoAndClientId(
            @Param("orderNo") String orderNo,
            @Param("clientId") UUID clientId);

    /**
     * True when a running order has this table as its primary table. A MERGED order does not keep its
     * table: when the merge kept the table, its open order_tables row moved to the target order.
     */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o
            WHERE o.clientId = :clientId
              AND (:orgId IS NULL OR o.orgId = :orgId)
              AND ((:tableId IS NOT NULL AND o.tableId = :tableId) OR (:tableNumber IS NOT NULL AND o.tableNumber = :tableNumber))
              AND o.isactive = 'Y'
              AND (o.orderStatus IS NULL OR UPPER(o.orderStatus) NOT IN ('COMPLETED', 'CANCELLED', 'VOID', 'PAID', 'MERGED'))
            """)
    boolean existsLiveOrderByTable(
            @Param("clientId") UUID clientId,
            @Param("orgId") UUID orgId,
            @Param("tableId") UUID tableId,
            @Param("tableNumber") String tableNumber);

    /** True when the order is still running (same status rule as {@link #existsLiveOrderByTable}). */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o
            WHERE o.clientId = :clientId
              AND o.id = :orderId
              AND o.isactive = 'Y'
              AND (o.orderStatus IS NULL OR UPPER(o.orderStatus) NOT IN ('COMPLETED', 'CANCELLED', 'VOID', 'PAID', 'MERGED'))
            """)
    boolean existsLiveOrderById(@Param("clientId") UUID clientId, @Param("orderId") UUID orderId);

    @Query("""
            SELECT o.clientId AS clientId,
                   COUNT(o.id) AS orderCount,
                   COALESCE(SUM(o.grandTotal), 0) AS totalGmv,
                   MAX(o.createdAt) AS lastOrderAt
            FROM Order o
            WHERE o.orderType = com.restaurant.pos.order.domain.OrderType.SALE
              AND (o.isactive IS NULL OR o.isactive = 'Y')
              AND (o.orderStatus IS NULL OR o.orderStatus <> 'MERGED')
            GROUP BY o.clientId
            """)
    List<ClientOrderStatsProjection> aggregateClientOrderStats();

    @Query("""
            SELECT COUNT(DISTINCT o.clientId)
            FROM Order o
            WHERE o.orderType = com.restaurant.pos.order.domain.OrderType.SALE
              AND (o.isactive IS NULL OR o.isactive = 'Y')
              AND o.createdAt >= :since
            """)
    long countActiveClientsSince(@Param("since") LocalDateTime since);

    @Query("""
            SELECT COUNT(o.id)
            FROM Order o
            WHERE o.orderType = com.restaurant.pos.order.domain.OrderType.SALE
              AND (o.isactive IS NULL OR o.isactive = 'Y')
              AND (o.orderStatus IS NULL OR o.orderStatus <> 'MERGED')
            """)
    long countAllSaleOrders();

    @Query("""
            SELECT COALESCE(SUM(o.grandTotal), 0)
            FROM Order o
            WHERE o.orderType = com.restaurant.pos.order.domain.OrderType.SALE
              AND (o.isactive IS NULL OR o.isactive = 'Y')
              AND (o.orderStatus IS NULL OR o.orderStatus <> 'MERGED')
            """)
    java.math.BigDecimal sumPlatformGmv();

}

