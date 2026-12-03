package com.example.base.service.receipt;

import com.example.base.entity.StorageLocation;
import com.example.base.exception.*;
import com.example.base.repository.ItemReceiptRepository;
import com.example.base.repository.StorageLocationRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class ReceiptLocationService {
    private final StorageLocationRepository locations;
    private final EntityManager entityManager;
    private final ItemReceiptRepository receipts;

    public ReceiptLocationService(StorageLocationRepository locations, EntityManager entityManager) {
        this(locations, entityManager, null);
    }

    @Autowired
    public ReceiptLocationService(StorageLocationRepository locations, EntityManager entityManager, ItemReceiptRepository receipts) {
        this.locations = locations;
        this.entityManager = entityManager;
        this.receipts = receipts;
    }

    public record Option(Long id, String code, String name, long usedSlots, int maxSlots, boolean full) {
        public Option(Long id, String code, String name) {
            this(id, code, name, 0L, 100, false);
        }
    }

    @Transactional(readOnly = true)
    public List<Option> options() {
        Map<Long, Long> usedByLoc = receipts == null ? Map.of()
                : receipts.countInStorageByLocation().stream()
                        .collect(Collectors.toMap(ItemReceiptRepository.LocationOccupancy::getLocationId,
                                ItemReceiptRepository.LocationOccupancy::getUsedSlots));
        return locations.findByActiveTrueOrderByNameAsc().stream().map(l -> {
            long used = usedByLoc.getOrDefault(l.getId(), 0L);
            int max = l.getMaxSlots();
            return new Option(l.getId(), l.getCode(), l.getName(), used, max, used >= max);
        }).toList();
    }

    // Called within the receipt write transaction. Historical inactive assignments may be kept.
    public StorageLocation resolve(Long id, StorageLocation existing) {
        if (id == null) return null;
        var all = locations.lockAll();
        StorageLocation location = all.stream().filter(l -> l.getId().equals(id)).findFirst().orElse(null);
        if (location == null) throw unavailable();
        entityManager.refresh(location, LockModeType.PESSIMISTIC_WRITE);
        if (!location.isActive()) throw unavailable();
        var visited = new java.util.HashSet<Long>();
        StorageLocation ancestor = location;
        while (ancestor.getParentId() != null) {
            if (!visited.add(ancestor.getId())) throw unavailable();
            Long parent = ancestor.getParentId();
            ancestor = all.stream().filter(l -> l.getId().equals(parent)).findFirst().orElseThrow(this::unavailable);
            if (!ancestor.isActive()) throw unavailable();
        }
        if (receipts != null) {
            long usedSlots = receipts.countByStorageLocation_IdAndStatus(location.getId(), "IN_STORAGE");
            int maxSlots = location.getMaxSlots();
            if (usedSlots >= maxSlots) {
                throw new AppException(ErrorCode.BAD_REQUEST,
                        "Vị trí lưu kho \"" + location.getName() + "\" đã đầy (" + usedSlots + "/" + maxSlots + " slot). Vui lòng chọn vị trí lưu kho khác.");
            }
        }
        return location;
    }

    private AppException unavailable() {
        return new AppException(ErrorCode.BAD_REQUEST, "Vị trí lưu giữ không tồn tại hoặc đã ngừng sử dụng. Vui lòng tải lại danh sách.");
    }
}
