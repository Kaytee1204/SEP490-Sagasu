import "../PersonalOffice.css";
import { useState } from "react";
import { CalendarDays, CheckCircle2, Package, XCircle } from "lucide-react";
import { useAuth } from "@/context/AuthContext";
import ImagePreviewGallery from "@/components/common/ImagePreviewGallery";
import { officeApi } from "../api/officeApi";
import { workflowApi } from "../api/workflowApi";
import useLoad from "../hooks/useLoad";
import { date, preparePostUpdate, validateRequiredText } from "../officeUtils";
import WorkflowPageFrame from "./WorkflowPageFrame";
import LoadState from "./LoadState";
import Notice from "./Notice";
import IntakeEvidencePicker from "./IntakeEvidencePicker";
import IntakePostEditor from "./IntakePostEditor";
import IntakeAssetFields from "./IntakeAssetFields";
import IntakeScheduleForm from "./IntakeScheduleForm";
import TransferStage from "./TransferStage";
import { transferStage } from "../transferStage";
import ConfirmActionPopup from "@/components/common/ConfirmActionPopup";

const outcomes = { RECEIVED: "Văn phòng đã nhận đồ", REJECTED: "Yêu cầu đã bị từ chối", CANCELLED: "Yêu cầu đã hủy" };
export default function OfficeTransferContent({ id, mine, openSchedule, onClose, onDone }) {
  const { user } = useAuth();
  const state = useLoad(() => workflowApi.transfer(id), id);
  const locations = useLoad(() => !mine && user?.role === "APPROVER" ? officeApi.locations() : Promise.resolve([]), "locations");
  const [selectedMode, setMode] = useState(openSchedule ? "schedule" : null);
  const [postDraft, setPostDraft] = useState(null);
  const [publicImages, setPublicImages] = useState([]);
  const [processingPublic, setProcessingPublic] = useState(false);
  const [form, setForm] = useState({ locationId: "", items: "", condition: "", reason: "", reconciliationNote: "" });
  const [checked, setChecked] = useState(false);
  const [files,setFiles] = useState([]);
  const [saving, setBusy] = useState(false);
  const [processingReceipt, setProcessingReceipt] = useState(false);
  const busy = saving || processingPublic || processingReceipt;
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState(null);
  const transfer = state.data;
  const pending = transfer?.status === "PENDING";
  const officer = !mine && user?.role === "APPROVER";
  const self = transfer && officer && transfer.requestedBy === user?.id;
  const mode = selectedMode === "schedule" && (!officer || self) ? null : selectedMode;
  const a = transfer?.appointment;
  const stage = transfer ? transferStage(transfer) : null;
  const needsSchedule = stage === "UNSCHEDULED";
  const receiving = mode === "receive";
  const change = (key, value) => setForm((old) => ({ ...old, [key]: value }));
  function updated(result) {
    setPostDraft(null); setPublicImages([]);
    setMode(null); setError("");setChecked(false);setFiles([]);setConfirmOpen(false);
    setNotice(result === "FAILED" ? { error: true, text: "Lịch đã hiện trên hệ thống. Email chưa gửi được, bạn có thể gửi lại." } : result === "SENT" ? { text: "Đã gửi thông tin lịch và hạn tiếp nhận qua email." } : { text: "Đã cập nhật yêu cầu." });
    state.reload();onDone();
  }
  async function resend() {
    if (busy) return;setBusy(true);setError("");
    try { updated(await workflowApi.resendIntake(id)); } catch (failure) { setError(failure.message); } finally { setBusy(false); }
  }
  const tooManyPublicImages = postDraft && postDraft.keptImageIds.length + publicImages.length > 5;
  function handleFormSubmit(event) {
    event.preventDefault();
    if (busy || (receiving && (!files.length || !checked || tooManyPublicImages))) return;
    setError("");
    if (validateRequiredText(event.currentTarget)) setConfirmOpen(true);
  }
  async function executeSubmit() {
    if (busy || (receiving && (!files.length || !checked || tooManyPublicImages))) return;
    setBusy(true);setError("");
    try { await workflowApi.decide(id, { ...form, decision: receiving ? "RECEIVED" : mine ? "CANCELLED" : "REJECTED", locationId: form.locationId ? Number(form.locationId) : null, expectedVersion: transfer.version, postUpdate: receiving ? postDraft : null },files,publicImages);updated(); }
    catch (failure) {setError(failure.message); setConfirmOpen(false);}finally {setBusy(false);}
  }
  const Frame=WorkflowPageFrame;
  return <Frame personal={mine} hideBack className={mine ? "" : "of-staff-transfer-detail"} title={mine ? "Gửi đồ đến văn phòng" : officer ? "Yêu cầu tiếp nhận đồ" : "Chi tiết chuyển giao"} onClose={onClose} busy={busy} resetKey={`${transfer?.version}:${mode}`}>
    {({ guard }) => <>
    <Notice error={notice?.error}>{notice?.text}</Notice>
    <LoadState state={state}>{transfer && <>
      {!pending && <div className={`of-transfer-outcome ${transfer.status === "RECEIVED" ? "is-received" : "is-ended"}`} role="status">
        {transfer.status === "RECEIVED" ? <CheckCircle2 size={28} /> : <XCircle size={28} />}
        <div><strong>{outcomes[transfer.status]}</strong><p>{date(transfer.processedAt)}</p></div>
      </div>}
      {mine ? (
        <><div className="of-intake-summary"><strong>{transfer.title}</strong><span>Yêu cầu #{id}</span></div><p className="of-muted">Người giao: {transfer.finder} · Gửi lúc {date(transfer.requestedAt)}</p></>
      ) : (
        <div className="of-transfer-detail-summary">
          <div className="of-transfer-item">
            {transfer.images?.[0] ? <img src={transfer.images[0]} alt="" /> : <span><Package size={24} aria-hidden="true" /></span>}
            <div>
              <small>Yêu cầu #{id} · Gửi lúc {date(transfer.requestedAt)}</small>
              <h2>{transfer.title}</h2>
              <p>Người giao: {transfer.finder || "Chưa ghi nhận"}</p>
            </div>
          </div>
          {pending && <TransferStage stage={stage} />}
          <button className="of-button of-transfer-close" disabled={busy} onClick={() => guard()}>Đóng</button>
        </div>
      )}
      <details open={mine || undefined} className="of-transfer-description"><summary>Thông tin và ảnh đồ vật</summary><p className="of-prose">{transfer.description}</p>
      <ImagePreviewGallery className="of-gallery" title="Ảnh đồ cần tiếp nhận"
        images={(transfer.currentPost?.images || transfer.images.map((url, index) => ({ id: index, url })))
          .map((image, index) => ({ ...image, name: `Ảnh đồ cần tiếp nhận ${index + 1}` }))} />
      </details>
      {!pending ? <>
        {transfer.reason && <div className="of-reason"><strong>Lý do:</strong><p className="of-prose">{transfer.reason}</p></div>}
        {transfer.reconciliationNote && <p className="of-prose">{transfer.reconciliationNote}</p>}
        {transfer.receiptId && <p>Hồ sơ tiếp nhận #{transfer.receiptId} · Văn phòng đang phụ trách đồ vật này.</p>}
        {transfer.receiptId && <dl className="of-facts">
          <div><dt>Tài sản và phụ kiện tiếp nhận</dt><dd className="of-prose">{transfer.receiptItems || "Chưa ghi nhận riêng"}</dd></div>
          <div><dt>Tình trạng tài sản khi tiếp nhận</dt><dd className="of-prose">{transfer.receiptCondition || "Chưa ghi nhận"}</dd></div>
        </dl>}
        {transfer.receiptId && <section><h3>Ảnh khi văn phòng tiếp nhận</h3>
          {transfer.receiptEvidence?.length ? <ImagePreviewGallery className="of-gallery" title="Ảnh tiếp nhận"
            images={transfer.receiptEvidence.map((url, index) => ({ id: index, url, name: `Ảnh tiếp nhận ${index + 1}` }))} />
            : <p className="of-muted">Phiếu cũ chưa lưu ảnh tiếp nhận riêng.</p>}
        </section>}
        {mine && <div className="of-actions"><button className="of-button" onClick={() => guard()}>Đóng</button></div>}
      </> : <>
        {transfer.activeClaims > 0 && <p className="of-muted">Đồ vật này có {transfer.activeClaims} yêu cầu nhận lại đồ.</p>}
        {a && <section className={`of-intake-appointment${needsSchedule ? " is-old" : ""}`}>
          <h3><CalendarDays size={18} /> {needsSchedule ? "Lịch hẹn cũ" : "Lịch mang đồ đến"}</h3>
          <dl className="of-facts">
            <div><dt>Giờ hẹn</dt><dd>{date(a.scheduledAt)}</dd></div>
            <div><dt>Địa điểm tiếp nhận</dt><dd>{a.location}</dd></div>
            {!needsSchedule && a.intakeDeadline && <div><dt>Hạn tiếp nhận</dt><dd>{date(a.intakeDeadline)}</dd></div>}
          </dl>
          {!needsSchedule && a.intakeDeadline && <p>Yêu cầu tự hủy nếu văn phòng chưa nhận đồ trước hạn tiếp nhận.</p>}
          {!needsSchedule && !a.intakeDeadline && <p>Lịch cũ chưa có hạn tiếp nhận.</p>}
          {!mine && !needsSchedule && a.emailStatus === "FAILED" && <p>Email thông báo chưa gửi được.</p>}
          {a.note && <p className="of-prose"><strong>Lời nhắn:</strong> {a.note}</p>}
          {a.cancellationReason && <p className="of-prose"><strong>Lý do:</strong> {a.cancellationReason}</p>}
        </section>}
        {!a && <p className="of-callout">{mine ? "Văn phòng sẽ hẹn bạn mang đồ đến. Bạn cứ giữ đồ cẩn thận trong lúc chờ nhé." : officer && !self ? "Chưa có lịch. Nếu người giao đã đến quầy, có thể ghi nhận tiếp nhận ngay." : "Văn phòng chưa hẹn ngày mang đồ đến."}</p>}
        <Notice error>{error}</Notice>
        {self && <Notice>Nhờ một nhân viên khác xử lý yêu cầu tiếp nhận của bạn.</Notice>}
        {!mode && (officer && !self) && <div className={`of-actions of-actions-wrap${mine ? "" : " of-transfer-taskbar"}`}>
          {needsSchedule && <button type="button" className="of-button of-primary" onClick={() => setMode("schedule")}>{a ? "Sắp xếp lịch mới" : "Hẹn mang đồ đến"}</button>}
          <button type="button" className={`of-button${needsSchedule ? "" : " of-primary"}`} onClick={() => { setPostDraft(preparePostUpdate(transfer.currentPost)); setPublicImages([]); setMode("receive"); }}>Tiếp nhận tại quầy</button>
        </div>}
        {!mode && (mine || officer && !self) && <details className="of-secondary-actions"><summary>{mine ? "Hủy yêu cầu tiếp nhận" : "Điều chỉnh yêu cầu"}</summary><div className="of-actions of-actions-wrap">
          {mine ? <><p>Chỉ hủy nếu bạn không còn muốn gửi đồ cho văn phòng.</p><button className="of-button of-danger" disabled={busy} onClick={() => setMode("withdraw")}>Hủy yêu cầu</button></> : <>
            {a?.status === "SCHEDULED" && <button className="of-button" disabled={busy} onClick={() => setMode("schedule")}>Đổi lịch hẹn</button>}
            {a?.status === "SCHEDULED" && a.intakeDeadline && <button className="of-button" disabled={busy} onClick={resend}>{busy ? "Đang gửi…" : "Gửi lại email lịch hẹn"}</button>}
            <button className="of-button of-danger" disabled={busy} onClick={() => setMode("reject")}>Từ chối tiếp nhận</button>
          </>}
        </div></details>}
        {mode === "schedule" && <IntakeScheduleForm transfer={transfer} onBusyChange={setBusy} onClose={() => guard(() => setMode(null))} onDone={updated} />}
        {["receive", "reject", "withdraw"].includes(mode) && <form className="of-form of-intake-form" onSubmit={handleFormSubmit}>
          <h3>{receiving ? "Ghi nhận đồ đã nhận" : mine ? "Hủy yêu cầu tiếp nhận" : "Từ chối yêu cầu tiếp nhận"}</h3>
          {receiving && <p className="of-callout">Vui lòng kiểm tra tài sản thực tế tại quầy trước khi xác nhận. Văn phòng tiếp nhận quyền lưu giữ sau khi lưu hồ sơ.</p>}
          {receiving ? <>
            {postDraft && <IntakePostEditor post={transfer.currentPost} original={transfer.originalPost}
              draft={postDraft} setDraft={setPostDraft} files={publicImages} setFiles={setPublicImages}
              disabled={busy} onProcessing={setProcessingPublic} />}
            <label>Vị trí lưu kho *<select required value={form.locationId} disabled={busy || locations.loading} onChange={(e) => change("locationId", e.target.value)}><option value="">Chọn vị trí</option>{(locations.data || []).filter((l) => l.active).map((l) => {
              const maxSlots = l.maxSlots ?? 100;
              const usedSlots = l.usedSlots ?? 0;
              const isFull = Boolean(l.full) || usedSlots >= maxSlots;
              return <option key={l.id} value={l.id} disabled={isFull}>{l.code} · {l.name} ({usedSlots}/{maxSlots} bài){isFull ? " — Đã đầy" : ""}</option>;
            })}</select></label>
            <Notice error>{locations.error}</Notice>
            <IntakeAssetFields items={form.items} condition={form.condition} onChange={change} disabled={busy} />
            {transfer.previousHandovers > 0 && <label>Đối chiếu việc giao lại đồ *<small>Đã có biên bản giao đồ trước đó. Ghi rõ người giao lại và tình trạng đồ thực tế.</small><textarea required maxLength={2000} value={form.reconciliationNote} disabled={busy} onChange={(e) => change("reconciliationNote", e.target.value)} /></label>}
            <IntakeEvidencePicker files={files} setFiles={setFiles} disabled={busy} onProcessing={setProcessingReceipt} />
          <label className="of-check"><input type="checkbox" required checked={checked} disabled={busy} onChange={(e) => setChecked(e.target.checked)} /><span>Tôi đã trực tiếp nhận và kiểm tra đúng đồ.</span></label>
          </> : <label>Lý do *<textarea required maxLength={2000} disabled={busy} value={form.reason} onChange={(e) => change("reason", e.target.value)} placeholder={mine ? "Vì sao bạn muốn hủy yêu cầu?" : "Giải thích ngắn gọn để người giao biết…"} /></label>}
          <div className="of-actions"><button type="button" className="of-button" disabled={busy} onClick={() => guard(() => setMode(null))}>Quay lại</button><button className={`of-button ${receiving ? "of-primary" : "of-danger"}`} disabled={busy || (receiving && (!files.length || !checked || tooManyPublicImages))}>{busy ? "Đang lưu…" : receiving ? "Xác nhận tiếp nhận và cập nhật bài đăng" : mine ? "Xác nhận hủy yêu cầu" : "Từ chối yêu cầu"}</button></div>
        </form>}
        <ConfirmActionPopup
          open={confirmOpen}
          variant={receiving ? "success" : "danger"}
          title={receiving ? "Xác nhận đã tiếp nhận đồ?" : mine ? "Bạn có chắc chắn hủy yêu cầu?" : "Từ chối yêu cầu tiếp nhận?"}
          description={receiving ? "Hệ thống sẽ lưu phiếu tiếp nhận, cập nhật nội dung công khai và chuyển quyền lưu giữ tài sản cho văn phòng." : mine ? "Yêu cầu gửi đồ về văn phòng sẽ bị hủy. Bạn có thể gửi lại sau nếu vẫn giữ đồ." : `Yêu cầu tiếp nhận "${transfer.title}" sẽ bị từ chối. Hành động này không thể hoàn tác.`}
          confirmLabel={receiving ? "Xác nhận tiếp nhận" : mine ? "Xác nhận hủy" : "Xác nhận từ chối"}
          cancelLabel="Quay lại"
          busy={busy}
          onConfirm={executeSubmit}
          onClose={() => setConfirmOpen(false)}
        />
      </>}
    </>}</LoadState>
    </>}
  </Frame>;
}
