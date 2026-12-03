import { useState } from 'react';
import { Expand, Eye, EyeOff, Shield } from 'lucide-react';
import ImageViewer from '@/components/common/ImageViewer';

function GalleryImage({ src, alt }) {
  const [failed, setFailed] = useState(false);
  if (failed || !src) {
    return <span className="post-gallery-placeholder" role="img" aria-label={alt}>Ảnh chưa khả dụng</span>;
  }
  return <img src={src} alt={alt} onError={() => setFailed(true)} />;
}

export default function ItemGallery({
  images,
  originalImages = [],
  redactedFlags = [],
  title,
  activeImage,
  onSelectImage,
}) {
  const [previewOpen, setPreviewOpen] = useState(false);
  const [showOriginal, setShowOriginal] = useState(false);

  const hasAnyOriginal = originalImages.some(Boolean);
  const currentRedacted = Boolean(redactedFlags[activeImage]);
  const currentHasOriginal = Boolean(originalImages[activeImage]);
  const displayedImages = images.map((url, idx) =>
    showOriginal && originalImages[idx] ? originalImages[idx] : url,
  );
  const previewImages = displayedImages.map((url, index) => ({
    id: index,
    url,
    name: `Ảnh ${index + 1} của ${title}${showOriginal && originalImages[index] ? ' (Ảnh gốc)' : ''}`,
  }));

  function openPreview(index) {
    onSelectImage(index);
    setPreviewOpen(true);
  }
  return (
    <section className="post-detail-card post-gallery" aria-label="Ảnh món đồ">
      {(currentRedacted || hasAnyOriginal) && (
        <div
          style={{
            display: 'flex',
            flexWrap: 'wrap',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 8,
            marginBottom: 10,
            padding: '8px 12px',
            borderRadius: 10,
            background: showOriginal && currentHasOriginal ? '#fef3c7' : '#f0fdfa',
            border: `1px solid ${showOriginal && currentHasOriginal ? '#fde68a' : '#ccfbf1'}`,
            fontSize: 12.5,
          }}
        >
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6, minWidth: 0, flex: '1 1 200px', lineHeight: 1.4, fontWeight: 600, color: showOriginal && currentHasOriginal ? '#92400e' : '#115e59' }}>
            <Shield size={14} style={{ flexShrink: 0 }} aria-hidden="true" />
            <span>
              {showOriginal && currentHasOriginal
                ? 'Đang xem ảnh gốc chưa che (Quản trị / Quản lý / Nhân viên)'
                : 'Ảnh đã được che mờ thông tin nhạy cảm'}
            </span>
          </span>
          {hasAnyOriginal && (
            <div style={{ display: 'inline-flex', flexShrink: 0, borderRadius: 8, border: '1px solid #cbd5e1', background: '#ffffff', padding: 2, gap: 2 }}>
              <button
                type="button"
                onClick={() => setShowOriginal(false)}
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 4,
                  padding: '4px 9px',
                  borderRadius: 6,
                  border: 'none',
                  background: !showOriginal ? '#0f766e' : 'transparent',
                  color: !showOriginal ? '#ffffff' : '#475569',
                  fontSize: 12,
                  fontWeight: 700,
                  cursor: 'pointer',
                }}
              >
                <EyeOff size={13} />
                Ảnh đã che
              </button>
              <button
                type="button"
                onClick={() => setShowOriginal(true)}
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 4,
                  padding: '4px 9px',
                  borderRadius: 6,
                  border: 'none',
                  background: showOriginal ? '#b45309' : 'transparent',
                  color: showOriginal ? '#ffffff' : '#475569',
                  fontSize: 12,
                  fontWeight: 700,
                  cursor: 'pointer',
                }}
              >
                <Eye size={13} />
                Ảnh gốc
              </button>
            </div>
          )}
        </div>
      )}

      <button type="button" disabled={!displayedImages.length} aria-label={`Xem ảnh ${activeImage + 1} của ${title}`}
        className="post-gallery-main" onClick={() => openPreview(activeImage)}>
        <GalleryImage
          key={displayedImages[activeImage] || 'empty'}
          src={displayedImages[activeImage]}
          alt={title}
        />
        {displayedImages.length > 0 && <span className="post-gallery-expand"><Expand size={15} aria-hidden="true" />Xem ảnh {activeImage + 1}/{displayedImages.length}</span>}
      </button>

      {displayedImages.length > 1 && <div className="post-gallery-thumbnails" aria-label="Các ảnh của món đồ">
        {displayedImages.map((img, i) => (
          <button
            key={i}
            type="button"
            onClick={() => onSelectImage(i)}
            aria-label={`Chọn ảnh ${i + 1} của ${title}`}
            aria-pressed={activeImage === i}
          >
            <GalleryImage key={img} src={img} alt={`Ảnh ${i + 1} của ${title}`} />
          </button>
        ))}
      </div>}
      {previewOpen && displayedImages.length > 0 && <ImageViewer images={previewImages} initialIndex={activeImage}
        title="Ảnh bài đăng" onIndexChange={onSelectImage} onClose={() => setPreviewOpen(false)} />}
    </section>
  );
}
