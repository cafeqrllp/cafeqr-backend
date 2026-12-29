package com.restaurant.pos.client.repository;

import com.restaurant.pos.client.domain.Organization;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface OrganizationRepository extends JpaRepository<Organization, UUID> {
    List<Organization> findAllByClientId(UUID clientId);
    List<Organization> findAllByClientIdAndIdIn(UUID clientId, Collection<UUID> ids);
    java.util.Optional<Organization> findByIdAndClientId(UUID id, UUID clientId);
    java.util.Optional<Organization> findByClientIdAndSlugIgnoreCase(UUID clientId, String slug);
    java.util.Optional<Organization> findByClientIdAndBranchCodeIgnoreCase(UUID clientId, String branchCode);
    List<Organization> findAllBySlugIgnoreCase(String slug);
    List<Organization> findByClientIdAndIsactive(UUID clientId, String isactive);
    boolean existsByClientIdAndSlugIgnoreCase(UUID clientId, String slug);
    boolean existsByClientIdAndSlugIgnoreCaseAndIdNot(UUID clientId, String slug, UUID id);
    java.util.Optional<Organization> findFirstByPhone(String phone);
    java.util.Optional<Organization> findFirstByWhatsappNumber(String whatsappNumber);
    @org.springframework.data.jpa.repository.Query("SELECT o FROM Organization o WHERE o.phone = :p OR o.whatsappNumber = :p")
    List<Organization> findAllByAnyPhone(@org.springframework.data.repository.query.Param("p") String phone);
    default java.util.Optional<Organization> findFirstByAnyPhone(String phone) {
        return findAllByAnyPhone(phone).stream().findFirst();
    }
}
