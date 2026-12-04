package com.example.base.mapper;

import com.example.base.dto.post.PostDetailDto;
import com.example.base.dto.post.PostSummaryDto;
import com.example.base.dto.post.OfficeReceiptDto;
import com.example.base.entity.Post;
import com.example.base.storage.ImageStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PostMapper {
    private final ImageStorage storage;
    private final com.example.base.repository.ChatQueryRepository chat;

    public PostSummaryDto toSummary(Post post) {
        return toSummary(post, null);
    }

    public PostSummaryDto toSummary(Post post, OfficeReceiptDto officeReceipt) {
        var category = post.getCategory();
        String thumbnail = null;
        if (!post.getImages().isEmpty()) {
            var image = post.getImages().getFirst();
            thumbnail = storage.readUrl(image.getStorageKey(), image.getImageUrl());
        }
        return new PostSummaryDto(post.getId(), post.getPostType(), post.getTitle(), category.getCategoryId(),
                category.getName(), post.getLocationText(), post.getEventAt(), post.getStatus(),
                post.getCreatedAt(), thumbnail, post.getCreatedBy().getFullName(), officeReceipt);
    }

    public PostDetailDto toDetail(Post post) {
        return toDetail(post, null);
    }

    public PostDetailDto toDetail(Post post, Long viewerId) {
        return toDetail(post, viewerId, null);
    }

    public PostDetailDto toDetail(Post post, Long viewerId, OfficeReceiptDto officeReceipt) {
        return toDetail(post, viewerId, officeReceipt, false);
    }

    public PostDetailDto toDetail(Post post, Long viewerId, OfficeReceiptDto officeReceipt, boolean canRequestOfficeHandover) {
        return toDetail(post, viewerId, null, officeReceipt, canRequestOfficeHandover);
    }

    public PostDetailDto toDetail(Post post, Long viewerId, com.example.base.entity.AccountRole viewerRole,
                                  OfficeReceiptDto officeReceipt, boolean canRequestOfficeHandover) {
        var category = post.getCategory();
        boolean isOwner = viewerId != null && (viewerId.equals(post.getAccount().getId())
                || (post.getCreatedBy() != null && viewerId.equals(post.getCreatedBy().getId())));
        boolean canViewOriginal = isOwner
                || viewerRole == com.example.base.entity.AccountRole.ADMIN
                || viewerRole == com.example.base.entity.AccountRole.MANAGER
                || viewerRole == com.example.base.entity.AccountRole.APPROVER;
        var images = post.getImages().stream().map(image -> {
            boolean redacted = image.getOriginalStorageKey() != null && !image.getOriginalStorageKey().isBlank();
            String originalUrl = (canViewOriginal && redacted)
                    ? storage.readUrl(image.getOriginalStorageKey(), null)
                    : null;
            return new PostDetailDto.ImageDto(image.getId(),
                    storage.readUrl(image.getStorageKey(), image.getImageUrl()),
                    image.getSortOrder(), originalUrl, redacted);
        }).toList();
        return new PostDetailDto(post.getId(), post.getPostType(), post.getTitle(), post.getDescription(),
                category.getCategoryId(), category.getName(), post.getLocationText(), post.getLatitude(),
                post.getLongitude(),
                post.getEventAt(), post.getStatus(), post.getCustodyMode(), post.getCreatedAt(), images,
                isOwner && officeReceipt == null, post.getModerationStatus(),
                post.getCreatedBy().getFullName(), officeReceipt, canRequestOfficeHandover, isOwner, isOwner && post.getHandoverRequestedAt()!=null,
                viewerId != null && officeReceipt == null && "FOUND".equals(post.getPostType())
                        && "P2P".equals(post.getCustodyMode()) && "RESERVED".equals(post.getStatus())
                        && "VISIBLE".equals(post.getModerationStatus()) && chat.canOpenForPost(post.getId(), viewerId));
    }
}
