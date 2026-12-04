import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Check,
  LoaderCircle,
  Paintbrush,
  RotateCcw,
  ScanFace,
  Shield,
  Square,
  Undo2,
  X,
} from 'lucide-react';
import { detectSensitiveRegions } from '@/features/items/api/postApi';
import { hasTransparency, markImagePrepared } from '@/utils/imageUploads';

const MASK_STYLES = [
  { id: 'mosaic', label: 'Ô vuông (Mosaic)' },
  { id: 'blur', label: 'Làm mờ (Blur)' },
  { id: 'solid', label: 'Che đen' },
];

/**
 * Vẽ 1 thao tác che (rect hoặc brush) lên canvas target với kích thước pixel (W x H).
 * Tất cả tọa độ lưu ở dạng chuẩn hóa [0..1] để độc lập với kích thước hiển thị và độ phân giải gốc.
 */
function applyOperationToContext(ctx, sourceImg, op, width, height) {
  if (!op) return;
  const style = op.style || 'mosaic';

  if (op.kind === 'rect') {
    const x = Math.max(0, Math.floor(op.x * width));
    const y = Math.max(0, Math.floor(op.y * height));
    const w = Math.min(width - x, Math.ceil(op.w * width));
    const h = Math.min(height - y, Math.ceil(op.h * height));
    if (w < 2 || h < 2) return;

    if (style === 'solid') {
      ctx.save();
      ctx.fillStyle = '#0f172a';
      ctx.fillRect(x, y, w, h);
      ctx.restore();
      return;
    }

    if (style === 'blur') {
      ctx.save();
      ctx.beginPath();
      ctx.rect(x, y, w, h);
      ctx.clip();
      const radius = Math.max(10, Math.round(Math.min(width, height) * 0.025));
      ctx.filter = `blur(${radius}px)`;
      // Vẽ hơi tràn biên để tránh viền mờ bị nhạt
      ctx.drawImage(sourceImg, 0, 0, width, height);
      ctx.drawImage(sourceImg, 0, 0, width, height);
      ctx.restore();
      return;
    }

    // Mặc định: mosaic (ô vuông pixelate)
    const blockSize = Math.max(10, Math.round(Math.min(width, height) * 0.022));
    const tinyW = Math.max(2, Math.ceil(w / blockSize));
    const tinyH = Math.max(2, Math.ceil(h / blockSize));
    const off = document.createElement('canvas');
    off.width = tinyW;
    off.height = tinyH;
    const octx = off.getContext('2d');
    octx.imageSmoothingEnabled = true;
    octx.drawImage(
      sourceImg,
      (x / width) * sourceImg.naturalWidth,
      (y / height) * sourceImg.naturalHeight,
      (w / width) * sourceImg.naturalWidth,
      (h / height) * sourceImg.naturalHeight,
      0,
      0,
      tinyW,
      tinyH,
    );
    ctx.save();
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(off, 0, 0, tinyW, tinyH, x, y, w, h);
    ctx.restore();
    return;
  }

  if (op.kind === 'brush' && Array.isArray(op.points) && op.points.length > 0) {
    const brushPx = Math.max(12, Math.round((op.size || 0.045) * Math.min(width, height)));

    if (style === 'solid') {
      ctx.save();
      ctx.strokeStyle = '#0f172a';
      ctx.fillStyle = '#0f172a';
      ctx.lineWidth = brushPx;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      drawBrushPath(ctx, op.points, width, height, brushPx);
      ctx.restore();
      return;
    }

    // Với mosaic/blur theo nét cọ: tạo lớp ảnh đã làm mờ/mosaic rồi clip theo nét cọ
    const layer = document.createElement('canvas');
    layer.width = width;
    layer.height = height;
    const lctx = layer.getContext('2d');

    if (style === 'blur') {
      const radius = Math.max(10, Math.round(Math.min(width, height) * 0.025));
      lctx.filter = `blur(${radius}px)`;
      lctx.drawImage(sourceImg, 0, 0, width, height);
    } else {
      const blockSize = Math.max(10, Math.round(Math.min(width, height) * 0.022));
      const tinyW = Math.max(4, Math.ceil(width / blockSize));
      const tinyH = Math.max(4, Math.ceil(height / blockSize));
      const tiny = document.createElement('canvas');
      tiny.width = tinyW;
      tiny.height = tinyH;
      tiny.getContext('2d').drawImage(sourceImg, 0, 0, tinyW, tinyH);
      lctx.imageSmoothingEnabled = false;
      lctx.drawImage(tiny, 0, 0, tinyW, tinyH, 0, 0, width, height);
    }

    const mask = document.createElement('canvas');
    mask.width = width;
    mask.height = height;
    const mctx = mask.getContext('2d');
    mctx.strokeStyle = '#000';
    mctx.fillStyle = '#000';
    mctx.lineWidth = brushPx;
    mctx.lineCap = 'round';
    mctx.lineJoin = 'round';
    drawBrushPath(mctx, op.points, width, height, brushPx);

    lctx.globalCompositeOperation = 'destination-in';
    lctx.drawImage(mask, 0, 0);
    ctx.drawImage(layer, 0, 0);
  }
}

function drawBrushPath(ctx, points, width, height, brushPx) {
  if (points.length === 1) {
    ctx.beginPath();
    ctx.arc(points[0].x * width, points[0].y * height, brushPx / 2, 0, Math.PI * 2);
    ctx.fill();
    return;
  }
  ctx.beginPath();
  ctx.moveTo(points[0].x * width, points[0].y * height);
  for (let i = 1; i < points.length; i += 1) {
    ctx.lineTo(points[i].x * width, points[i].y * height);
  }
  ctx.stroke();
}

export default function ImageRedactModal({
  open,
  file,
  initialOps = [],
  onClose,
  onSave,
}) {
  const canvasRef = useRef(null);
  const imgRef = useRef(null);
  const [imgLoaded, setImgLoaded] = useState(false);
  const [tool, setTool] = useState('rect'); // 'rect' | 'brush'
  const [maskStyle, setMaskStyle] = useState('mosaic'); // 'mosaic' | 'blur' | 'solid'
  const [brushSize, setBrushSize] = useState(0.05); // normalized to min(w, h)
  const [ops, setOps] = useState(initialOps);
  const [draftOp, setDraftOp] = useState(null);
  const [drawing, setDrawing] = useState(false);
  const [detecting, setDetecting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [statusMsg, setStatusMsg] = useState('');
  const [errorMsg, setErrorMsg] = useState('');

  useEffect(() => {
    if (!open || !file) return undefined;
    setOps(Array.isArray(initialOps) ? initialOps : []);
    setDraftOp(null);
    setStatusMsg('');
    setErrorMsg('');
    setImgLoaded(false);

    const objectUrl = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      imgRef.current = img;
      setImgLoaded(true);
    };
    img.onerror = () => {
      setErrorMsg('Không tải được ảnh để chỉnh sửa.');
    };
    img.src = objectUrl;

    return () => {
      URL.revokeObjectURL(objectUrl);
      imgRef.current = null;
    };
  }, [open, file, initialOps]);

  const redraw = useCallback(() => {
    const canvas = canvasRef.current;
    const img = imgRef.current;
    if (!canvas || !img || !imgLoaded) return;

    const maxW = 760;
    const maxH = 440;
    const scale = Math.min(maxW / img.naturalWidth, maxH / img.naturalHeight, 1);
    const displayW = Math.max(1, Math.round(img.naturalWidth * scale));
    const displayH = Math.max(1, Math.round(img.naturalHeight * scale));

    if (canvas.width !== displayW || canvas.height !== displayH) {
      canvas.width = displayW;
      canvas.height = displayH;
    }

    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, displayW, displayH);
    ctx.drawImage(img, 0, 0, displayW, displayH);

    for (const op of ops) {
      applyOperationToContext(ctx, img, op, displayW, displayH);
    }

    if (draftOp) {
      applyOperationToContext(ctx, img, draftOp, displayW, displayH);
      if (draftOp.kind === 'rect') {
        ctx.save();
        ctx.strokeStyle = '#0d9488';
        ctx.lineWidth = 2;
        ctx.setLineDash([6, 4]);
        ctx.strokeRect(
          draftOp.x * displayW,
          draftOp.y * displayH,
          draftOp.w * displayW,
          draftOp.h * displayH,
        );
        ctx.restore();
      }
    }
  }, [imgLoaded, ops, draftOp]);

  useEffect(() => {
    redraw();
  }, [redraw]);

  if (!open || !file) return null;

  const getNormalizedPoint = (event) => {
    const canvas = canvasRef.current;
    if (!canvas) return { x: 0, y: 0 };
    const rect = canvas.getBoundingClientRect();
    const clientX = event.touches ? event.touches[0].clientX : event.clientX;
    const clientY = event.touches ? event.touches[0].clientY : event.clientY;
    const x = Math.min(1, Math.max(0, (clientX - rect.left) / rect.width));
    const y = Math.min(1, Math.max(0, (clientY - rect.top) / rect.height));
    return { x, y };
  };

  const handlePointerDown = (event) => {
    if (detecting || saving || !imgLoaded) return;
    event.preventDefault();
    const pt = getNormalizedPoint(event);
    setDrawing(true);
    setErrorMsg('');
    if (tool === 'rect') {
      setDraftOp({
        kind: 'rect',
        style: maskStyle,
        startX: pt.x,
        startY: pt.y,
        x: pt.x,
        y: pt.y,
        w: 0,
        h: 0,
      });
    } else {
      setDraftOp({
        kind: 'brush',
        style: maskStyle,
        size: brushSize,
        points: [pt],
      });
    }
  };

  const handlePointerMove = (event) => {
    if (!drawing || !draftOp) return;
    event.preventDefault();
    const pt = getNormalizedPoint(event);
    if (draftOp.kind === 'rect') {
      const x = Math.min(draftOp.startX, pt.x);
      const y = Math.min(draftOp.startY, pt.y);
      const w = Math.abs(pt.x - draftOp.startX);
      const h = Math.abs(pt.y - draftOp.startY);
      setDraftOp({ ...draftOp, x, y, w, h });
    } else {
      setDraftOp({ ...draftOp, points: [...draftOp.points, pt] });
    }
  };

  const finishDrawing = () => {
    if (!drawing || !draftOp) return;
    setDrawing(false);
    if (draftOp.kind === 'rect') {
      if (draftOp.w >= 0.01 && draftOp.h >= 0.01) {
        setOps((prev) => [
          ...prev,
          { kind: 'rect', style: draftOp.style, x: draftOp.x, y: draftOp.y, w: draftOp.w, h: draftOp.h },
        ]);
      }
    } else if (draftOp.points.length > 0) {
      setOps((prev) => [...prev, draftOp]);
    }
    setDraftOp(null);
  };

  const handleAutoDetect = async () => {
    if (detecting || saving) return;
    setDetecting(true);
    setErrorMsg('');
    setStatusMsg('');
    try {
      const result = await detectSensitiveRegions(file);
      if (result?.serviceAvailable === false) {
        setErrorMsg(result.message || 'Dịch vụ AI tạm thời chưa kết nối. Bạn có thể kéo khung che thủ công.');
        return;
      }
      const regions = Array.isArray(result?.regions) ? result.regions : [];
      if (!regions.length) {
        setStatusMsg('Không phát hiện khuôn mặt hoặc mã QR trên ảnh này. Bạn có thể kéo khung hoặc dùng cọ để che thủ công.');
        return;
      }
      const newOps = regions.map((r) => ({
        kind: 'rect',
        style: maskStyle,
        x: r.x,
        y: r.y,
        w: r.width,
        h: r.height,
        auto: true,
        label: r.label,
      }));
      setOps((prev) => [...prev, ...newOps]);
      const parts = [];
      if (result.faceCount > 0) parts.push(`${result.faceCount} khuôn mặt`);
      if (result.qrCount > 0) parts.push(`${result.qrCount} mã QR`);
      setStatusMsg(`Đã tự động che ${parts.join(' và ')}. Bạn có thể khoanh thêm hoặc bấm Hoàn tác.`);
    } catch (err) {
      setErrorMsg(err?.message || 'Chưa thể chạy nhận diện tự động. Bạn vẫn có thể che thủ công.');
    } finally {
      setDetecting(false);
    }
  };

  const handleSave = async () => {
    const img = imgRef.current;
    if (!img || saving) return;
    if (ops.length === 0) {
      onSave({ redactedFile: file, operations: [], isRedacted: false });
      return;
    }

    setSaving(true);
    setErrorMsg('');
    try {
      const maxExportDim = 2048;
      const exportScale = Math.min(1, maxExportDim / Math.max(img.naturalWidth, img.naturalHeight));
      const outW = Math.max(1, Math.round(img.naturalWidth * exportScale));
      const outH = Math.max(1, Math.round(img.naturalHeight * exportScale));

      const out = document.createElement('canvas');
      out.width = outW;
      out.height = outH;
      const ctx = out.getContext('2d', { willReadFrequently: true });
      ctx.clearRect(0, 0, outW, outH);
      ctx.imageSmoothingEnabled = true;
      ctx.imageSmoothingQuality = 'high';
      ctx.drawImage(img, 0, 0, outW, outH);
      for (const op of ops) {
        applyOperationToContext(ctx, img, op, outW, outH);
      }

      const keepPng = hasTransparency(ctx, outW, outH);
      const outType = keepPng ? 'image/png' : 'image/jpeg';
      const outExt = keepPng ? 'png' : 'jpg';
      const encodeCanvas = (mime, quality) =>
        new Promise((resolve, reject) => {
          out.toBlob(
            (b) => (b ? resolve(b) : reject(new Error('Không thể xuất ảnh đã che.'))),
            mime,
            quality,
          );
        });

      let blob = await encodeCanvas(outType, keepPng ? undefined : 0.86);
      if (!keepPng && blob.size > 900 * 1024) {
        blob = await encodeCanvas(outType, 0.8);
      }
      const baseName = (file.name || 'redacted').replace(/\.[^.]+$/, '') || 'redacted';
      const redactedFile = markImagePrepared(
        new File([blob], `${baseName}.${outExt}`, {
          type: outType,
          lastModified: Date.now(),
        }),
      );
      onSave({ redactedFile, operations: ops, isRedacted: true });
    } catch (err) {
      setErrorMsg(err?.message || 'Không lưu được ảnh đã che.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-[1200] flex items-center justify-center bg-slate-900/70 p-3 backdrop-blur-xs sm:p-5"
      role="dialog"
      aria-modal="true"
      aria-label="Che thông tin nhạy cảm trên ảnh"
      onClick={() => !saving && !detecting && onClose()}
    >
      <div
        className="flex max-h-[94vh] w-full max-w-4xl flex-col overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-2xl"
        onClick={(e) => e.stopPropagation()}
      >
        {/* Header */}
        <header className="flex items-start justify-between gap-2.5 border-b border-slate-200 px-3.5 py-3 sm:items-center sm:px-5 sm:py-3.5">
          <div className="flex min-w-0 items-start gap-2.5 sm:items-center">
            <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-teal-50 text-teal-700 sm:h-9 sm:w-9">
              <Shield size={18} />
            </span>
            <div className="min-w-0">
              <h3 className="text-sm font-bold text-slate-900 sm:text-base">Che thông tin cá nhân trên ảnh</h3>
              <p className="text-[11px] leading-snug text-slate-500 sm:text-xs">
                Người khác chỉ thấy ảnh đã che. Bạn và quản lý vẫn xem lại được ảnh gốc.
              </p>
            </div>
          </div>
          <button
            type="button"
            disabled={saving || detecting}
            onClick={onClose}
            className="shrink-0 rounded-lg p-1.5 text-slate-500 hover:bg-slate-100 hover:text-slate-800"
            aria-label="Đóng"
          >
            <X size={20} />
          </button>
        </header>

        {/* Toolbar */}
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 bg-slate-50 px-3.5 py-2.5 sm:gap-2.5 sm:px-5 sm:py-3">
          <div className="flex flex-wrap items-center gap-2">
            {/* Công cụ vẽ */}
            <div className="inline-flex rounded-xl border border-slate-200 bg-white p-0.5">
              <button
                type="button"
                onClick={() => setTool('rect')}
                className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                  tool === 'rect' ? 'bg-teal-700 text-white' : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                <Square size={14} />
                Kéo khung
              </button>
              <button
                type="button"
                onClick={() => setTool('brush')}
                className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                  tool === 'brush' ? 'bg-teal-700 text-white' : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                <Paintbrush size={14} />
                Cọ bôi
              </button>
            </div>

            {/* Kiểu che */}
            <select
              value={maskStyle}
              onChange={(e) => setMaskStyle(e.target.value)}
              aria-label="Kiểu che mờ"
              className="rounded-xl border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 outline-none focus:border-teal-600"
            >
              {MASK_STYLES.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.label}
                </option>
              ))}
            </select>

            {/* Kích thước cọ nếu đang chọn Cọ bôi */}
            {tool === 'brush' && (
              <label className="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-3 py-1 text-xs font-medium text-slate-600">
                <span>Cỡ cọ</span>
                <input
                  type="range"
                  min={0.02}
                  max={0.12}
                  step={0.01}
                  value={brushSize}
                  onChange={(e) => setBrushSize(Number(e.target.value))}
                  className="w-20 accent-teal-700"
                />
              </label>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {/* Nút AI tự động che Mặt & Mã QR */}
            <button
              type="button"
              disabled={detecting || saving || !imgLoaded}
              onClick={handleAutoDetect}
              className="inline-flex items-center gap-1.5 rounded-xl border border-teal-200 bg-teal-50 px-3 py-1.5 text-xs font-bold text-teal-800 transition hover:bg-teal-100 disabled:opacity-50"
            >
              {detecting ? <LoaderCircle size={14} className="animate-spin" /> : <ScanFace size={14} />}
              {detecting ? 'Đang quét Mặt & QR…' : 'Tự động che (Mặt & Mã QR)'}
            </button>

            <button
              type="button"
              disabled={ops.length === 0 || saving}
              onClick={() => setOps((prev) => prev.slice(0, -1))}
              className="inline-flex items-center gap-1 rounded-xl border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-100 disabled:opacity-40"
              title="Hoàn tác bước vừa vẽ"
            >
              <Undo2 size={14} />
              Hoàn tác
            </button>

            <button
              type="button"
              disabled={ops.length === 0 || saving}
              onClick={() => {
                setOps([]);
                setStatusMsg('');
              }}
              className="inline-flex items-center gap-1 rounded-xl border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-100 disabled:opacity-40"
              title="Xóa hết các vùng che"
            >
              <RotateCcw size={14} />
              Ảnh gốc
            </button>
          </div>
        </div>

        {/* Status / Error banners */}
        {(statusMsg || errorMsg) && (
          <div className="px-5 pt-3">
            {statusMsg && (
              <p className="rounded-xl border border-teal-200 bg-teal-50 px-3.5 py-2 text-xs font-medium text-teal-900">
                {statusMsg}
              </p>
            )}
            {errorMsg && (
              <p className="rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2 text-xs font-medium text-rose-800">
                {errorMsg}
              </p>
            )}
          </div>
        )}

        {/* Canvas Workspace */}
        <div className="flex min-h-[220px] flex-1 items-center justify-center overflow-auto bg-slate-100/80 p-2.5 sm:p-4">
          {!imgLoaded ? (
            <div className="flex items-center gap-2 text-sm text-slate-500">
              <LoaderCircle size={18} className="animate-spin" />
              Đang tải ảnh…
            </div>
          ) : (
            <canvas
              ref={canvasRef}
              onMouseDown={handlePointerDown}
              onMouseMove={handlePointerMove}
              onMouseUp={finishDrawing}
              onMouseLeave={finishDrawing}
              onTouchStart={handlePointerDown}
              onTouchMove={handlePointerMove}
              onTouchEnd={finishDrawing}
              className="max-h-[55vh] max-w-full cursor-crosshair touch-none rounded-lg border border-slate-300 bg-white shadow-md sm:max-h-none"
            />
          )}
        </div>

        {/* Footer */}
        <footer className="flex flex-wrap items-center justify-between gap-2.5 border-t border-slate-200 bg-white px-3.5 py-3 sm:gap-3 sm:px-5 sm:py-3.5">
          <span className="text-[11px] font-medium text-slate-600 sm:text-xs">
            {ops.length > 0
              ? `Đã tạo ${ops.length} vùng che mờ — kéo trên ảnh để che thêm.`
              : 'Kéo trên ảnh để khoanh vùng cần che (số CCCD, mã SV, biển số…) hoặc bấm Tự động che.'}
          </span>
          <div className="flex w-full items-center justify-end gap-2 sm:w-auto sm:gap-2.5">
            <button
              type="button"
              disabled={saving}
              onClick={onClose}
              className="flex-1 rounded-xl border border-slate-200 px-3.5 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50 sm:flex-initial sm:px-4"
            >
              Hủy
            </button>
            <button
              type="button"
              disabled={saving || !imgLoaded}
              onClick={handleSave}
              className="inline-flex flex-1 items-center justify-center gap-1.5 rounded-xl bg-teal-700 px-3.5 py-2 text-sm font-semibold text-white hover:bg-teal-800 disabled:opacity-50 sm:flex-initial sm:px-4"
            >
              {saving ? <LoaderCircle size={15} className="animate-spin" /> : <Check size={15} />}
              {saving ? 'Đang lưu…' : ops.length > 0 ? 'Áp dụng vùng che' : 'Giữ nguyên ảnh gốc'}
            </button>
          </div>
        </footer>
      </div>
    </div>
  );
}
