import logging
import os
from typing import Any, Dict, List

import cv2
import numpy as np

logger = logging.getLogger("ai_service.sensitive_detector")


class SensitiveRegionDetector:
    """
    Phát hiện tự động các vùng nhạy cảm cần che mờ (Mức 1 - dùng OpenCV có sẵn):
    1. Khuôn mặt (chân dung trên CCCD, Thẻ sinh viên, bằng lái, ảnh chụp người) bằng OpenCV YuNet (FaceDetectorYN).
    2. Mã QR (trên CCCD gắn chip, thẻ sinh viên, thẻ ngân hàng) bằng cv2.QRCodeDetector.
    Trả về tọa độ chuẩn hóa [0..1] để Frontend vẽ trực tiếp lên Canvas ở mọi độ phân giải.
    """

    def __init__(self) -> None:
        base_dir = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        weights_dir = os.path.join(base_dir, "weights")
        self.yunet_path = os.path.join(weights_dir, "face_detection_yunet_2023mar.onnx")
        self.yunet_detector = None

        if hasattr(cv2, "FaceDetectorYN") and os.path.exists(self.yunet_path):
            try:
                self.yunet_detector = cv2.FaceDetectorYN.create(
                    self.yunet_path,
                    "",
                    (320, 320),
                    0.55,  # score_threshold: nhạy tốt với cả ảnh thẻ nhỏ trên CCCD/thẻ SV
                    0.3,   # nms_threshold
                    50,    # top_k
                )
            except Exception as ex:
                logger.warning("Could not initialize OpenCV FaceDetectorYN: %s", ex)

        # Fallback CascadeClassifier cho môi trường OpenCV 4.x cũ nếu không có YuNet
        self.face_cascades: List[Any] = []
        if self.yunet_detector is None and hasattr(cv2, "CascadeClassifier"):
            cascade_dir = getattr(cv2.data, "haarcascades", "")
            for path in (
                os.path.join(weights_dir, "haarcascade_frontalface_default.xml"),
                os.path.join(cascade_dir, "haarcascade_frontalface_default.xml"),
            ):
                if os.path.exists(path):
                    clf = cv2.CascadeClassifier(path)
                    if not clf.empty():
                        self.face_cascades.append(clf)

        self.qr_detector = cv2.QRCodeDetector() if hasattr(cv2, "QRCodeDetector") else None
        logger.info(
            "SensitiveRegionDetector ready (yunet=%s, haar=%d, qr=%s)",
            self.yunet_detector is not None,
            len(self.face_cascades),
            self.qr_detector is not None,
        )

    def detect_bytes(self, image_bytes: bytes) -> Dict[str, Any]:
        if not image_bytes:
            return {"regions": [], "faceCount": 0, "qrCount": 0, "width": 0, "height": 0}

        arr = np.frombuffer(image_bytes, dtype=np.uint8)
        img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
        if img is None:
            raise ValueError("Không thể đọc dữ liệu hình ảnh.")

        orig_h, orig_w = img.shape[:2]
        if orig_h <= 0 or orig_w <= 0:
            return {"regions": [], "faceCount": 0, "qrCount": 0, "width": 0, "height": 0}

        # Chuẩn hóa kích thước trung gian nếu ảnh quá lớn để giữ tốc độ < 100ms
        max_side = 1280
        work = img
        if max(orig_h, orig_w) > max_side:
            scale = max_side / float(max(orig_h, orig_w))
            work = cv2.resize(
                img,
                (max(1, int(orig_w * scale)), max(1, int(orig_h * scale))),
                interpolation=cv2.INTER_AREA,
            )

        work_h, work_w = work.shape[:2]
        raw_boxes: List[Dict[str, Any]] = []

        # 1. Phát hiện khuôn mặt (Face)
        face_boxes = self._detect_faces(work, work_w, work_h)
        raw_boxes.extend(face_boxes)

        # 2. Phát hiện mã QR (QR Code)
        qr_boxes = self._detect_qr_codes(work, work_w, work_h)
        raw_boxes.extend(qr_boxes)

        return {
            "regions": raw_boxes,
            "faceCount": len(face_boxes),
            "qrCount": len(qr_boxes),
            "width": orig_w,
            "height": orig_h,
        }

    def _detect_faces(self, img: np.ndarray, img_w: int, img_h: int) -> List[Dict[str, Any]]:
        candidates: List[tuple] = []

        if self.yunet_detector is not None:
            try:
                self.yunet_detector.setInputSize((img_w, img_h))
                _, faces = self.yunet_detector.detect(img)
                if faces is not None and len(faces) > 0:
                    for face in faces:
                        x, y, w, h = int(face[0]), int(face[1]), int(face[2]), int(face[3])
                        if w >= 12 and h >= 12:
                            candidates.append((x, y, w, h))
            except Exception as ex:
                logger.warning("YuNet face detection error: %s", ex)
        elif self.face_cascades:
            gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
            gray = cv2.equalizeHist(gray)
            min_dim = max(24, int(min(img_w, img_h) * 0.045))
            for clf in self.face_cascades:
                detected = clf.detectMultiScale(gray, scaleFactor=1.1, minNeighbors=5, minSize=(min_dim, min_dim))
                if len(detected) > 0:
                    for (x, y, w, h) in detected:
                        candidates.append((int(x), int(y), int(w), int(h)))
                    break

        merged = self._dedupe_boxes(candidates, iou_threshold=0.35)
        results: List[Dict[str, Any]] = []
        for (x, y, w, h) in merged:
            # Mở rộng nhẹ 10-12% để che trọn khuôn mặt / ảnh thẻ
            pad_x = int(w * 0.10)
            pad_y = int(h * 0.12)
            nx = max(0, x - pad_x)
            ny = max(0, y - pad_y)
            nw = min(img_w - nx, w + 2 * pad_x)
            nh = min(img_h - ny, h + 2 * pad_y)
            results.append(
                {
                    "type": "FACE",
                    "label": "Khuôn mặt",
                    "x": round(nx / float(img_w), 5),
                    "y": round(ny / float(img_h), 5),
                    "width": round(nw / float(img_w), 5),
                    "height": round(nh / float(img_h), 5),
                }
            )
        return results

    def _detect_qr_codes(self, img: np.ndarray, img_w: int, img_h: int) -> List[Dict[str, Any]]:
        if self.qr_detector is None:
            return []

        polygons: List[np.ndarray] = []
        try:
            ok, points = self.qr_detector.detectMulti(img)
            if ok and points is not None and len(points) > 0:
                for poly in points:
                    polygons.append(np.array(poly, dtype=np.float32).reshape(-1, 2))
        except Exception:
            pass

        if not polygons:
            try:
                ok, points = self.qr_detector.detect(img)
                if ok and points is not None and len(points) > 0:
                    polygons.append(np.array(points, dtype=np.float32).reshape(-1, 2))
            except Exception:
                pass

        raw_boxes: List[tuple] = []
        for pts in polygons:
            xs = pts[:, 0]
            ys = pts[:, 1]
            x1 = max(0, int(np.floor(np.min(xs))))
            y1 = max(0, int(np.floor(np.min(ys))))
            x2 = min(img_w, int(np.ceil(np.max(xs))))
            y2 = min(img_h, int(np.ceil(np.max(ys))))
            w = x2 - x1
            h = y2 - y1
            if w >= 12 and h >= 12:
                raw_boxes.append((x1, y1, w, h))

        merged = self._dedupe_boxes(raw_boxes, iou_threshold=0.35)
        results: List[Dict[str, Any]] = []
        for (x, y, w, h) in merged:
            pad_x = max(4, int(w * 0.08))
            pad_y = max(4, int(h * 0.08))
            nx = max(0, x - pad_x)
            ny = max(0, y - pad_y)
            nw = min(img_w - nx, w + 2 * pad_x)
            nh = min(img_h - ny, h + 2 * pad_y)
            results.append(
                {
                    "type": "QR",
                    "label": "Mã QR",
                    "x": round(nx / float(img_w), 5),
                    "y": round(ny / float(img_h), 5),
                    "width": round(nw / float(img_w), 5),
                    "height": round(nh / float(img_h), 5),
                }
            )
        return results

    @staticmethod
    def _dedupe_boxes(boxes: List[tuple], iou_threshold: float = 0.35) -> List[tuple]:
        if len(boxes) <= 1:
            return boxes
        sorted_boxes = sorted(boxes, key=lambda b: b[2] * b[3], reverse=True)
        kept: List[tuple] = []
        for box in sorted_boxes:
            x1, y1, w1, h1 = box
            area1 = float(w1 * h1)
            duplicate = False
            for kx, ky, kw, kh in kept:
                ix1 = max(x1, kx)
                iy1 = max(y1, ky)
                ix2 = min(x1 + w1, kx + kw)
                iy2 = min(y1 + h1, ky + kh)
                inter = max(0, ix2 - ix1) * max(0, iy2 - iy1)
                union = area1 + float(kw * kh) - inter
                if union > 0 and (inter / union) >= iou_threshold:
                    duplicate = True
                    break
            if not duplicate:
                kept.append(box)
        return kept
