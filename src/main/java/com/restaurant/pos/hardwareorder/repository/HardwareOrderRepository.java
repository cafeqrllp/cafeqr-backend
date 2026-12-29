package com.restaurant.pos.hardwareorder.repository;

import com.restaurant.pos.hardwareorder.domain.HardwareOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface HardwareOrderRepository extends JpaRepository<HardwareOrder, UUID> {
    Optional<HardwareOrder> findByRazorpayOrderId(String razorpayOrderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM HardwareOrder h WHERE h.razorpayOrderId = :razorpayOrderId")
    Optional<HardwareOrder> findByRazorpayOrderIdForUpdate(@Param("razorpayOrderId") String razorpayOrderId);

    Optional<HardwareOrder> findByRazorpayPaymentId(String razorpayPaymentId);
}
