package com.finvault.holdings;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface HoldingRepository extends JpaRepository<HoldingEntity, Long> {
    List<HoldingEntity> findByAssetTypeOrderByCurrentValueDesc(String assetType);
    List<HoldingEntity> findAllByOrderByAssetTypeAscCurrentValueDesc();
    List<HoldingEntity> findByUserIdAndAssetTypeOrderByCurrentValueDesc(Long userId, String assetType);
    List<HoldingEntity> findByUserIdOrderByAssetTypeAscCurrentValueDesc(Long userId);
    List<HoldingEntity> findByUserIdIsNullAndAssetTypeOrderByCurrentValueDesc(String assetType);
    List<HoldingEntity> findByUserIdIsNullOrderByAssetTypeAscCurrentValueDesc();
    List<HoldingEntity> findByUserIdOrUserIdIsNullOrderByAssetTypeAscCurrentValueDesc(Long userId);
}
