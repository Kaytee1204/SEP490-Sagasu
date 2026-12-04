export const IMAGE_ACCEPT = '.jpg,.jpeg,.jfif,.png,.webp,.heic,.heif,image/jpeg,image/png,image/webp,image/heic,image/heif';
export const IMAGE_FORMATS = 'JPG/JPEG/JFIF, PNG, WebP, HEIC/HEIF';
export const IMAGE_MAX_BYTES = 5 * 1024 * 1024;
export const IMAGE_COMPRESS_TARGET_BYTES = 900 * 1024;
export const POST_MAX_TOTAL_BYTES = 25 * 1024 * 1024;
export const REQUEST_MAX_TOTAL_BYTES = 50 * 1024 * 1024;
const SKIP_JPEG_COMPRESS_BYTES = 450 * 1024;
const SKIP_PNG_COMPRESS_BYTES = 300 * 1024;
const MAX_OPTIMAL_DIMENSION = 2048;
const MAX_PIXELS = 20_000_000;
const preparedImages = new WeakMap();

export function markImagePrepared(file) {
  if (file instanceof Blob) {
    preparedImages.set(file, Promise.resolve(file));
  }
  return file;
}

export function formatFileSizeMb(bytes) {
  if (!bytes || bytes <= 0) return '0 MB';
  const mb = bytes / (1024 * 1024);
  return mb < 0.1 ? '0.1 MB' : `${mb.toFixed(1)} MB`;
}

async function imageFormat(file) {
  const bytes = new Uint8Array(await file.slice(0, 64).arrayBuffer());
  const text = (start, length) => String.fromCharCode(...bytes.slice(start, start + length));
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'jpeg';
  if ([137, 80, 78, 71, 13, 10, 26, 10].every((value, index) => bytes[index] === value)) return 'png';
  if (text(0, 4) === 'RIFF' && text(8, 4) === 'WEBP') return 'webp';
  if (text(4, 4) === 'ftyp') {
    const brands = [text(8, 4)];
    const boxSize = new DataView(bytes.buffer).getUint32(0);
    for (let offset = 16; offset + 4 <= Math.min(boxSize, bytes.length); offset += 4) brands.push(text(offset, 4));
    if (!brands.some(brand => ['avif', 'avis'].includes(brand)) &&
        brands.some(brand => ['heic', 'heix', 'hevc', 'hevx', 'heim', 'heis', 'hevm', 'hevs', 'mif1', 'msf1'].includes(brand))) return 'heic';
  }
  throw new Error(`Ảnh “${file.name}” không thuộc các định dạng hỗ trợ: ${IMAGE_FORMATS}.`);
}

function imageFile(blob, source, extension) {
  const base = (source.name || 'anh').replace(/\.[^.]+$/, '') || 'anh';
  return new File([blob], `${base}.${extension}`, { type: blob.type, lastModified: source.lastModified ?? Date.now() });
}

async function bitmapFor(file, format) {
  if (format === 'heic') {
    // Load the offline decoder only when an iPhone image is selected.
    const { heicTo } = await import('heic-to/csp');
    return heicTo({ blob: file, type: 'bitmap' });
  }
  try {
    return await createImageBitmap(file, { imageOrientation: 'from-image' });
  } catch {
    return createImageBitmap(file);
  }
}

export function hasTransparency(context, width, height) {
  const { data } = context.getImageData(0, 0, width, height);
  for (let offset = 3; offset < data.length; offset += 4) if (data[offset] !== 255) return true;
  return false;
}

const encode = (canvas, mime, quality) => new Promise((resolve, reject) => {
  canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error('Không tạo được ảnh. Vui lòng chọn lại.')), mime, quality);
});

async function convertImage(file, format, targetBytes, hardMaxBytes = IMAGE_MAX_BYTES) {
  let bitmap;
  const canvas = document.createElement('canvas');
  try {
    bitmap = await bitmapFor(file, format);
    if (!bitmap.width || !bitmap.height) throw new Error('Ảnh không có kích thước hợp lệ.');
    // Giữ nguyên 100% tỷ lệ khung hình gốc (không cắt xén, không méo hình), giới hạn cạnh dài ở 2048px (2K sắc nét)
    let scale = Math.min(
      1,
      Math.sqrt(MAX_PIXELS / (bitmap.width * bitmap.height)),
      MAX_OPTIMAL_DIMENSION / Math.max(bitmap.width, bitmap.height),
    );
    let mime;
    for (let attempt = 0; attempt < 6; attempt++) {
      canvas.width = Math.max(1, Math.round(bitmap.width * scale));
      canvas.height = Math.max(1, Math.round(bitmap.height * scale));
      const context = canvas.getContext('2d', { willReadFrequently: true });
      if (!context) throw new Error('Trình duyệt không xử lý được ảnh.');
      context.clearRect(0, 0, canvas.width, canvas.height);
      context.imageSmoothingEnabled = true;
      context.imageSmoothingQuality = 'high';
      context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
      mime ||= hasTransparency(context, canvas.width, canvas.height) ? 'image/png' : 'image/jpeg';
      let blob = await encode(canvas, mime, 0.86);
      if (blob.size > targetBytes && mime === 'image/jpeg') {
        blob = await encode(canvas, mime, 0.8);
      }
      // Với ảnh PNG có nền trong suốt thực sự, giữ nguyên độ nét miễn không vượt hardMaxBytes (5 MB)
      const effectiveLimit = mime === 'image/png' && attempt === 0 ? Math.min(hardMaxBytes, 2 * 1024 * 1024) : targetBytes;
      if (blob.size <= effectiveLimit || (attempt >= 2 && blob.size <= hardMaxBytes)) {
        return imageFile(blob, file, mime === 'image/png' ? 'png' : 'jpg');
      }
      scale *= 0.85;
    }
    throw new Error('Ảnh vẫn vượt giới hạn sau khi xử lý. Vui lòng chọn ảnh nhỏ hơn.');
  } catch (problem) {
    throw new Error(`Không xử lý được ảnh “${file.name}”. ${problem instanceof Error ? problem.message : 'Vui lòng chọn ảnh khác hoặc xuất ảnh sang JPG/PNG.'}`);
  } finally {
    bitmap?.close();
    canvas.width = canvas.height = 0;
  }
}

export async function prepareImageFiles(files, { maxBytes = IMAGE_MAX_BYTES, allowPdf = false, pdfMaxBytes = 10 * 1024 * 1024 } = {}) {
  const prepared = [];
  // Process sequentially so selecting five large photos does not decode all five at once.
  for (const file of files) {
    const pdf = allowPdf && String.fromCharCode(...new Uint8Array(await file.slice(0, 5).arrayBuffer())) === '%PDF-';
    const limit = pdf ? pdfMaxBytes : maxBytes;
    if (!file.size || file.size > limit) throw new Error(`Tệp “${file.name}” phải có dung lượng lớn hơn 0 và không quá ${limit / 1048576} MB.`);
    if (pdf) { prepared.push(file); continue; }
    let pending = preparedImages.get(file);
    if (!pending) {
      pending = (async () => {
        const format = await imageFormat(file);
        if (format === 'jpeg' || format === 'png') {
          const mime = format === 'jpeg' ? 'image/jpeg' : 'image/png';
          const ext = format === 'jpeg' ? 'jpg' : 'png';
          const originalWrapped = imageFile(new Blob([file], { type: mime }), file, ext);
          const skipThreshold = format === 'jpeg' ? SKIP_JPEG_COMPRESS_BYTES : SKIP_PNG_COMPRESS_BYTES;
          if (file.size <= skipThreshold || typeof createImageBitmap !== 'function') {
            return originalWrapped;
          }
          try {
            const compressed = await convertImage(file, format, Math.min(maxBytes, IMAGE_COMPRESS_TARGET_BYTES), maxBytes);
            // Chỉ dùng bản nén nếu thực sự nhỏ hơn bản gốc (không bao giờ làm tăng dung lượng hay nén thừa)
            return compressed.size < originalWrapped.size ? compressed : originalWrapped;
          } catch {
            return originalWrapped;
          }
        }
        return convertImage(file, format, Math.min(maxBytes, IMAGE_COMPRESS_TARGET_BYTES), maxBytes);
      })();
      preparedImages.set(file, pending);
    }
    try {
      const image = await pending;
      if (image.size > maxBytes) throw new Error(`Ảnh “${file.name || 'đính kèm'}” vượt giới hạn ${maxBytes / 1048576} MB.`);
      preparedImages.set(image, Promise.resolve(image));
      prepared.push(image);
    } catch (problem) {
      preparedImages.delete(file);
      throw problem;
    }
  }
  return prepared;
}

export async function prepareImageFormData(form) {
  const prepared = new FormData();
  let totalImageBytes = 0;
  for (const [name, value] of form.entries()) {
    const image = value instanceof Blob && (name === 'images' || name === 'originalImages' || value.type.startsWith('image/') ||
      /\.(jpe?g|jfif|png|webp|heic|heif)$/i.test(value.name || ''));
    if (image) {
      try {
        // Cover restored drafts and selections retained across a frontend update, too.
        const [file] = await prepareImageFiles([value], { maxBytes: Math.max(IMAGE_MAX_BYTES, value.size) });
        totalImageBytes += file.size;
        if (totalImageBytes > REQUEST_MAX_TOTAL_BYTES) {
          const limitErr = new Error('Tổng dung lượng ảnh tải lên quá lớn (vượt quá giới hạn cho phép). Vui lòng chọn ảnh nhẹ hơn hoặc bỏ bớt ảnh.');
          limitErr.status = 400;
          limitErr.code = 'TOTAL_UPLOAD_TOO_LARGE';
          throw limitErr;
        }
        prepared.append(name, file, file.name);
      } catch (problem) {
        problem.status = problem.status || 400;
        problem.code = problem.code || 'IMAGE_PREPARATION_FAILED';
        throw problem;
      }
    } else if (value instanceof Blob) prepared.append(name, value, value.name || 'blob');
    else prepared.append(name, value);
  }
  return prepared;
}
