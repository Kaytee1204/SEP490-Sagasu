import { Camera, Plus, Shield, ShieldCheck, X, ImageOff } from 'lucide-react';
import { useRef, useState } from 'react';
import ImagePreviewGallery from '@/components/common/ImagePreviewGallery';
import { IMAGE_ACCEPT, IMAGE_FORMATS } from '@/utils/imageUploads';
import { receiptPreviewImages } from '../receiptUtils';

export function ReceiptImage({ src, alt, className = '' }) {
  const [failed, setFailed] = useState(false);
  if (!src || failed) return <div className={`flex items-center justify-center bg-slate-100 text-slate-600 ${className}`} title="Ảnh chưa tải được. Tải lại phiếu để lấy liên kết mới."><ImageOff size={22} /></div>;
  return <img src={src} alt={alt} className={className} onError={() => setFailed(true)} />;
}

export default function ReceiptImagePicker({ kept, files, onAdd, onRemoveOld, onRemoveNew, onRedactNew, error, disabled }) {
  const input = useRef(null);
  const total = kept.length + files.length;
  const previewImages = [...receiptPreviewImages(kept), ...files.map((image, index) => ({
    id: image.preview, url: image.preview, name: `Ảnh mới ${index + 1}`,
  }))];
  return <div className="relative">
    <div className="mb-4 flex items-start justify-between gap-3">
      <div><p className="text-base font-semibold text-slate-800">Ảnh hiện trường & đồ vật <span className="text-rose-600">*</span></p><p className="mt-1 text-sm leading-5 text-slate-600">1–5 ảnh {IMAGE_FORMATS}, tối đa 5 MB/ảnh (tổng không quá 25 MB). Chụp rõ toàn cảnh và các hư hỏng nếu có.</p></div>
      <span className="shrink-0 rounded-md bg-slate-100 px-2 py-1 text-sm font-semibold text-slate-600">{total}/5 ảnh</span>
    </div>
    <input ref={input} type="file" accept={IMAGE_ACCEPT} multiple disabled={disabled} className="sr-only" aria-label="Chọn ảnh đồ vật"
      onChange={(event) => { onAdd(Array.from(event.target.files || [])); event.target.value = ''; }} />
    {total > 0 && <ImagePreviewGallery title="Ảnh hồ sơ" images={previewImages}>
      {openImage => <div className="mb-3 grid grid-cols-2 gap-3 sm:grid-cols-3">
      {kept.map((image, index) => <div key={image.id} className="group relative overflow-hidden rounded-xl border border-slate-200">
        <button type="button" className="image-preview-trigger w-full disabled:cursor-default" onClick={() => openImage(image.id)}
          disabled={!image.url} aria-label={`Xem ảnh đã lưu ${index + 1}`}>
          <ReceiptImage key={image.url} src={image.url} alt={image.originalUrl ? `Ảnh đã che ${index + 1}` : `Ảnh đã lưu ${index + 1}`} className="aspect-[4/3] w-full object-cover" />
        </button>
        {image.originalUrl && <button type="button" onClick={() => openImage(`original-${image.id}`)}
          aria-label={`Xem ảnh gốc ${index + 1}`} className="block w-full border-t border-slate-200 px-2 py-2 text-left text-xs font-semibold text-teal-800 hover:underline">Xem ảnh gốc</button>}
        <button type="button" disabled={disabled} aria-label={`Bỏ ảnh đã lưu ${index + 1}`} onClick={() => onRemoveOld(image.id)} className="absolute right-2 top-2 rounded-full bg-white p-1.5 text-slate-700 shadow hover:bg-rose-50 hover:text-rose-700 disabled:opacity-50"><X size={15} /></button>
      </div>)}
      {files.map((image, index) => <div key={image.preview} className="flex flex-col overflow-hidden rounded-xl border border-teal-200 bg-white">
        <div className="relative">
          <button type="button" className="image-preview-trigger w-full" onClick={() => openImage(image.preview)} aria-label={`Xem ảnh mới ${index + 1}`}>
            <img src={image.preview} alt={`Ảnh mới ${index + 1}`} className="aspect-[4/3] w-full object-cover" />
          </button>
          <span className="absolute bottom-2 left-2 rounded bg-teal-800 px-2 py-1 text-xs font-medium text-white">{image.redacted ? 'Đã che' : 'Ảnh mới'}</span>
          <button type="button" disabled={disabled} aria-label={`Bỏ ảnh mới ${index + 1}`} onClick={() => onRemoveNew(index)} className="absolute right-2 top-2 rounded-full bg-white p-1.5 text-slate-700 shadow hover:bg-rose-50 hover:text-rose-700 disabled:opacity-50"><X size={15} /></button>
        </div>
        {onRedactNew && (
          <button
            type="button"
            disabled={disabled}
            onClick={() => onRedactNew(index)}
            className={`inline-flex items-center justify-center gap-1.5 border-t border-teal-100 px-2.5 py-2 text-xs font-bold transition ${
              image.redacted
                ? 'bg-teal-50 text-teal-800 hover:bg-teal-700 hover:text-white'
                : 'bg-slate-50 text-teal-700 hover:bg-teal-700 hover:text-white'
            } disabled:opacity-50`}
          >
            {image.redacted ? <ShieldCheck size={13} /> : <Shield size={13} />}
            <span>{image.redacted ? 'Sửa vùng che' : 'Che mờ ảnh'}</span>
          </button>
        )}
      </div>)}
      </div>}
    </ImagePreviewGallery>}
    {total < 5 && <button type="button" disabled={disabled} onClick={() => input.current?.click()}
      className={`flex w-full flex-col items-center justify-center gap-2 rounded-xl border-2 border-dashed border-slate-200 bg-slate-50/70 p-5 text-slate-600 transition hover:border-teal-400 hover:bg-teal-50 hover:text-teal-700 disabled:opacity-50 ${total === 0 ? 'min-h-40' : ''}`}>
      {total ? <Plus size={22} /> : <Camera size={30} strokeWidth={1.5} />}<span className="text-base font-semibold">{total ? 'Thêm ảnh' : 'Chọn ảnh từ thiết bị'}</span>
      {!total && <span className="text-sm">Có thể chọn nhiều ảnh cùng lúc</span>}
    </button>}
    {error && <p role="alert" className="mt-2 text-base text-rose-700">{error}</p>}
  </div>;
}
