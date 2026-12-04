import { useState } from 'react';
import ImageViewer from './ImageViewer';

export default function ImagePreviewGallery({ images, title, className, children }) {
  const [preview, setPreview] = useState(null);
  const available = images.filter(image => image.url);
  const originals = available.filter(image => image.originalUrl);

  function openImage(id, original = false) {
    const source = original ? originals.map(image => ({ ...image, url: image.originalUrl, name: `${image.name} (ảnh gốc)` })) : available;
    const index = source.findIndex(image => image.id === id);
    if (index >= 0) setPreview({ images: source, index });
  }

  return <>
    {children ? children(openImage) : available.length > 0 && (
      <div className={className}>
        {available.map(image => (
          <div className="image-preview-tile" key={image.id}>
            <button type="button" className="image-preview-trigger" onClick={() => openImage(image.id)} aria-label={`Xem ${image.name}`}>
              <img src={image.url} alt={image.name} loading="lazy" />
            </button>
            {image.originalUrl && <button type="button" className="image-preview-original" onClick={() => openImage(image.id, true)}
              aria-label={`Xem bản gốc của ${image.name}`}>Xem ảnh gốc</button>}
          </div>
        ))}
      </div>
    )}
    {preview && <ImageViewer title={title} images={preview.images} initialIndex={preview.index}
      onClose={() => setPreview(null)} />}
  </>;
}
