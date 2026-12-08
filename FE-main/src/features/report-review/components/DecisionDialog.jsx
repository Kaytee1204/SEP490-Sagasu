import { useState } from "react";
import { reviewApi } from "../api";
import { Dialog, ErrorBox } from "./Shared";
import { appealActionHelp, handoverActionLabel, labels, officeAppealActionHelp } from "../format";
const warnings = {
  REQUEST_POST_CORRECTION: "Người đăng sẽ nhận yêu cầu chỉnh sửa và có thể xem hướng dẫn trong hồ sơ.",
  HIDE_POST: "Bài đăng sẽ được ẩn khỏi tìm kiếm công khai.",
  BAN_POST_7_DAYS: "Người đăng bị chặn tạo bài đăng mới trong 7 ngày kể từ khi lưu kết luận.",
  BAN_CLAIM_7_DAYS: "Người yêu cầu bị chặn gửi hồ sơ nhận đồ mới trong 7 ngày, kể cả hồ sơ qua văn phòng.",
  WARN_ACCOUNT: "Gửi cảnh báo và lưu lý do vào lịch sử xử lý của báo cáo.",
  SUSPEND_ACCOUNT:
    "Tài khoản được chọn sẽ bị đình chỉ truy cập. Quản lý chỉ xử lý tài khoản người dùng hoặc nhân viên tiếp nhận.",
  HOLD: "Tạm dừng tiếp nhận và bàn giao đồ liên quan đến báo cáo này.",
  RELEASE:
    "Gỡ lệnh tạm dừng của báo cáo này. Lệnh từ báo cáo khác vẫn có hiệu lực.",
  HANDOVER_CORRECTION: "Hai bên sẽ nhận hướng dẫn riêng và có 12 giờ làm việc để phản hồi. Các câu hỏi trước đó được đóng. Hồ sơ tiếp tục mở để quản lý kiểm tra kết quả.",
  HANDOVER_VERIFY_HOLDER: "Ghi việc cần xác minh cho quản lý phụ trách. Hồ sơ tiếp tục nằm trong hàng Cần xử lý.",
  HANDOVER_UNVERIFIED: "Đóng báo cáo và gửi lý do cho hai bên. Lượt giao chưa xác minh sẽ chờ người nhận xác nhận thủ công.",
  HANDOVER_COMPLETED:
    "Xác nhận đồ đã trả đúng người: hoàn tất bàn giao, đóng bài đăng và các yêu cầu đang chờ.",
  HANDOVER_CONTINUE:
    "Kết thúc sự cố và cho người nhận thêm 7 ngày để xác nhận hoặc báo sự cố. Hệ thống sẽ tự hoàn tất khi hết hạn nếu không có sự cố đang xử lý.",
  HANDOVER_RETRY: "Hủy lượt giao hiện tại và giữ nguyên người đã được chấp thuận. Người nhặt có thể ghi nhận lượt giao mới.",
  HANDOVER_REOPEN: "Thu hồi chấp thuận, đưa hồ sơ về chờ xét duyệt và mở lại việc chọn người nhận.",
  CLAIM_VIOLATION_REJECT: "Bác hồ sơ được báo cáo và gửi lý do cho người yêu cầu.",
  CLAIM_VIOLATION_BLOCK: "Yêu cầu này bị bác. Người gửi không thể gửi yêu cầu khác trên cùng bài đăng.",
  REQUEST_ITEM_RECOVERY: "Gửi hướng dẫn thu hồi cho các bên. Bàn giao tiếp tục tạm dừng trong khi quản lý xác minh kết quả.",
  CONFIRM_ITEM_RECOVERY: "Ghi nhận món đồ đã về người giữ sau khi đối chiếu bằng chứng.",
  RESOLVE:
    "Ghi kết quả giải quyết. Phiếu trả đồ đã hoàn tất sẽ không bị đảo ngược.",
  DISMISS:
    "Bác bỏ báo cáo với lý do rõ ràng. Người liên quan sẽ nhận được kết luận.",
};
const findings = {
  VIOLATION: "Có vi phạm",
  NO_VIOLATION: labels.NO_VIOLATION,
};
const officeFindings = ["OFFICE_ISSUE_CONFIRMED", "OFFICE_ISSUE_DISMISSED"];
const appealFindings = {
  INSUFFICIENT_EVIDENCE: "Chưa đủ căn cứ để thay đổi người nhận",
  INVALID_CLAIM: "Đã xác minh yêu cầu nhận đồ của người gửi tranh chấp là sai",
};
const batchActions = ["RESOLVE", "DISMISS", ...Object.keys(findings)];
const handoverFindings = {
  VIOLATION: "Có vi phạm",
  NO_VIOLATION: "Không phát hiện vi phạm",
  INSUFFICIENT_EVIDENCE: "Chưa đủ căn cứ",
};
const handoverRoles = { FINDER: "Người nhặt", CLAIMANT: "Người nhận" };
const handoverMeasureLabels = {
  BAN_POST_7_DAYS: "Cấm đăng tin trong 7 ngày",
  BAN_CLAIM_7_DAYS: "Cấm gửi yêu cầu nhận đồ mới trong 7 ngày",
  CLAIM_VIOLATION_BLOCK: "Từ chối yêu cầu nhận đồ và chặn gửi lại trên bài này",
};
const handoverMeasureHelp = {
  BAN_POST_7_DAYS: "Người nhặt không thể tạo bài đăng mới trong 7 ngày kể từ khi lưu kết luận.",
  BAN_CLAIM_7_DAYS: "Người nhận không thể gửi yêu cầu nhận đồ mới trong 7 ngày, kể cả yêu cầu qua văn phòng.",
  CLAIM_VIOLATION_BLOCK: "Yêu cầu nhận đồ của người nhận bị từ chối. Người này không thể gửi lại yêu cầu trên bài đăng này.",
};
// Rejecting the claim only fits a ruling that withdraws the approval; other rulings keep the same recipient.
function handoverMeasures(violator, ruling) {
  if (violator === "FINDER") return ["BAN_POST_7_DAYS"];
  if (violator === "CLAIMANT") return ruling === "HANDOVER_REOPEN" ? ["CLAIM_VIOLATION_BLOCK", "BAN_CLAIM_7_DAYS"] : ["BAN_CLAIM_7_DAYS"];
  return [];
}

export default function DecisionDialog({ action: initialAction, data, onClose, onSaved }) {
  const outcome = initialAction === "CONCLUDE_HANDOVER";
  const [choice, setChoice] = useState(outcome && data.actions.length === 1 ? data.actions[0] : "");
  const action = outcome ? choice : initialAction;
  const measures = ["HANDOVER_CORRECTION", "REQUEST_ITEM_RECOVERY", "CONFIRM_ITEM_RECOVERY", "HANDOVER_VERIFY_HOLDER", "HOLD", "RELEASE"];
  const outcomes = ["HANDOVER_COMPLETED", "HANDOVER_CONTINUE", "HANDOVER_RETRY", "HANDOVER_REOPEN", "RESOLVE", "DISMISS", "HANDOVER_UNVERIFIED"];
  const isHandoverConclusion = data.caseKind === "HANDOVER_ISSUE" && outcomes.includes(action);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [selected, setSelected] = useState([]);
  const [sameIncident, setSameIncident] = useState(false);
  const officeConclusion = action === "CONCLUDE_OFFICE_ISSUE";
  const structured = action === "CONCLUDE_VIOLATION" || officeConclusion;
  const choices = officeConclusion
    ? officeFindings.filter(value => data.actions.includes(value)).map(value => [value, labels[value]])
    : Object.entries(findings);
  const [finding, setFinding] = useState("");
  const [measure, setMeasure] = useState("");
  const [handoverFinding, setHandoverFinding] = useState("");
  const [violator, setViolator] = useState("");
  const [handoverMeasure, setHandoverMeasure] = useState("");
  const requiresMeasure = structured && finding === "VIOLATION"
    && (data.report.post_id != null || data.report.claim_id != null);
  const decision = structured ? finding : action;
  const effect = measure || decision;
  const candidates = data.caseKind !== "HANDOVER_ISSUE" && !measure && batchActions.includes(decision) ? (data.related || []).filter(r =>
    ["OPEN","IN_REVIEW"].includes(r.status) && r.assigned_to === data.report.assigned_to &&
    r.kind === data.caseKind &&
    ["reason_code","post_id","claim_id","message_id","reported_account_id"].every(key => (r[key] ?? null) === (data.report[key] ?? null))) : [];
  const [conclusion, setConclusion] = useState(""),
    [holder, setHolder] = useState(""),
    [appealFinding, setAppealFinding] = useState(""),
    [custodyVerified, setCustody] = useState(false),
    [wrongRecipientVerified, setWrongRecipientVerified] = useState(false),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const accountAction = ["WARN_ACCOUNT", "SUSPEND_ACCOUNT"].includes(effect);
  const isRecoveryRequest = action === "REQUEST_ITEM_RECOVERY";
  const isKeepApproval = action === "APPEAL_KEEP";
  const isWrongRecipientDecision = action === "APPEAL_WRONG_RECIPIENT";
  const requiresRecoveryCheck = data.recoveryRequested && action === "HANDOVER_CONTINUE";
  const confirmingCorrection = ["HANDOVER_COMPLETED", "RESOLVE"].includes(action) && ["HANDOVER_WRONG_ITEM", "HANDOVER_MISSING_ITEMS"].includes(data.report.reason_code) && data.caseKind === "HANDOVER_ISSUE";
  const officeHandover = data.handoverSource === "OFFICE";
  const p2pRuling = isHandoverConclusion && !officeHandover;
  const violationFound = p2pRuling && handoverFinding === "VIOLATION";
  const measureOptions = violationFound ? handoverMeasures(violator, action) : [];
  const requiresCustody = confirmingCorrection || requiresRecoveryCheck
    || ["HANDOVER_COMPLETED", "HANDOVER_RETRY", "HANDOVER_REOPEN", "CONFIRM_ITEM_RECOVERY"].includes(action)
    || (isKeepApproval && data.recoveryRequested);
  const officeAppeal = data.appeal?.claim_type === "OFFICE";
  const warning = effect === "HANDOVER_CONTINUE" && data.issuePhase === "BEFORE"
    ? "Đóng sự cố để hai bên tiếp tục hẹn giao. Người nhặt ghi nhận giao đồ sau khi đã trao đồ thực tế."
    : (data.caseKind === "CLAIM_APPEAL" && (officeAppeal ? officeAppealActionHelp : appealActionHelp)[effect]) || warnings[effect];
  const unresolvedInquiries = data.inquiries.filter(item => !item.responded_at && !item.closed_at);
  const overdue = unresolvedInquiries.some(item => item.overdue);
  function changeDecision(setValue, value) {
    setValue(value);
    setSelected([]);
    setSameIncident(false);
  }

  const cannotSubmit = busy || !decision || !conclusion.trim() || (requiresMeasure && !measure)
    || (isRecoveryRequest && !holder) || (requiresCustody && !custodyVerified)
    || (isKeepApproval && !appealFinding)
    || (isWrongRecipientDecision && !wrongRecipientVerified) || (selected.length > 0 && !sameIncident)
    || (p2pRuling && (!handoverFinding || (violationFound && (!violator || !measureOptions.includes(handoverMeasure)))));

  function submit(event) {
    event.preventDefault();
    if (cannotSubmit) return;
    if (officeConclusion || isHandoverConclusion || isWrongRecipientDecision || isKeepApproval) {
      void executeSubmit();
      return;
    }
    setError("");
    setConfirmOpen(true);
  }

  async function executeSubmit() {
    if (cannotSubmit) return;
    setBusy(true);
    setError("");
    try {
      if (selected.length) {
        await reviewApi.batch({reports:[data.report,...candidates.filter(r => selected.includes(r.report_id))].map(r => ({id:r.report_id,version:r.version})), action: decision, conclusion:conclusion.trim(), sameIncidentConfirmed:sameIncident});
        onSaved(await reviewApi.detail(data.report.report_id));
        onClose();
        return;
      }
      onSaved(
        await reviewApi.act(data.report.report_id, {
          version: data.report.version,
          action: decision,
          measure: measure || null,
          conclusion: conclusion.trim(),
          targetId: isRecoveryRequest ? Number(holder) : accountAction ? data.report.reported_account_id : null,
          custodyVerified,
          ...(isKeepApproval && { appealFinding }),
          ...(isWrongRecipientDecision && { wrongRecipientVerified }),
          ...(p2pRuling && { handoverFinding: {
            finding: handoverFinding,
            violator: violationFound ? violator : null,
            measure: violationFound ? handoverMeasure : null,
          } }),
        }),
      );
      onClose();
    } catch (e) {
      if (data.caseKind === "CLAIM_APPEAL") {
        const latest = await reviewApi.detail(data.report.report_id).catch(() => null);
        if (latest && ["RESOLVED","REJECTED"].includes(latest.report.status)) {
          onSaved(latest);
          onClose();
          return;
        }
      }
      setError(e.message);
      setConfirmOpen(false);
    } finally {
      setBusy(false);
    }
  }
  if (confirmOpen) {
    const back = () => setConfirmOpen(false);
    return (
      <Dialog title="Xác nhận thực hiện quyết định?" busy={busy} onClose={back}>
        <p className="rr-callout">{warning || conclusion.trim()}</p>
        <footer className="rr-actions">
          <button type="button" autoFocus disabled={busy} onClick={back}>
            Quay lại
          </button>
          <button type="button" className="rr-primary" disabled={busy} onClick={executeSubmit}>
            {busy ? "Đang lưu…" : "Xác nhận thực hiện"}
          </button>
        </footer>
      </Dialog>
    );
  }

  return (
    <Dialog title={officeConclusion ? "Kết luận sự cố bàn giao" : outcome ? "Xử lý sự cố bàn giao" : structured ? "Ghi kết luận vi phạm" : data.caseKind === "HANDOVER_ISSUE" ? handoverActionLabel(action, data) : labels[action]} busy={busy} onClose={onClose}>
      <form onSubmit={submit} className="rr-stack rr-decision-form">
        {outcome && <label>
          Chọn cách xử lý *
          <select autoFocus required disabled={busy} value={choice} onChange={event => {
            changeDecision(setChoice, event.target.value);
            setHandoverFinding("");
            setViolator("");
            setHandoverMeasure("");
            setCustody(false);
            setHolder("");
            setError("");
          }}>
            <option value="">Chọn một phương án…</option>
            {[["Tiếp tục xử lý", measures], ["Kết luận sự cố", outcomes]].map(([label, options]) => {
              const available = options.filter(value => data.actions.includes(value));
              return available.length > 0 && <optgroup key={label} label={label}>
                {available.map(value => <option key={value} value={value}>{handoverActionLabel(value, data)}</option>)}
              </optgroup>;
            })}
          </select>
        </label>}
        {structured && <>
          <fieldset className="rr-decision-choice" disabled={busy}>
            <legend>Kết luận *</legend>
            {choices.map(([value, label]) => <label key={value}>
              <input type="radio" name="finding" value={value} required checked={finding === value}
                onChange={() => { changeDecision(setFinding, value); setMeasure(""); }} />
              {label}
            </label>)}
          </fieldset>
          {finding === "VIOLATION" && <label>
            Biện pháp áp dụng{requiresMeasure && " *"}
            <select required={requiresMeasure} value={measure} disabled={busy} onChange={event => changeDecision(setMeasure, event.target.value)}>
              <option value="" disabled={requiresMeasure}>{requiresMeasure ? "Chọn biện pháp" : "Ghi nhận vi phạm"}</option>
              {(data.availableMeasures || []).map(value => <option key={value} value={value}>{labels[value]}</option>)}
            </select>
            {requiresMeasure && !data.availableMeasures?.length && <small>Hiện không có biện pháp áp dụng cho hồ sơ này.</small>}
          </label>}
        </>}
        {p2pRuling && <>
          <fieldset className="rr-decision-choice" disabled={busy}>
            <legend>Kết luận vi phạm *</legend>
            {Object.entries(handoverFindings).map(([value, label]) => {
              const unavailable = value === "VIOLATION" && action === "HANDOVER_UNVERIFIED";
              return <label key={value}>
                <input type="radio" name="handoverFinding" value={value} required disabled={unavailable}
                  checked={handoverFinding === value}
                  onChange={() => { setHandoverFinding(value); setViolator(""); setHandoverMeasure(""); }} />
                {label}
              </label>;
            })}
            {action === "HANDOVER_UNVERIFIED" && <small>Sự cố chưa xác minh được nên không thể kết luận có vi phạm.</small>}
          </fieldset>
          {violationFound && <fieldset className="rr-decision-choice" disabled={busy}>
            <legend>Bên vi phạm *</legend>
            {(data.handoverParties || []).map(party => <label key={party.role}>
              <input type="radio" name="violator" value={party.role} required checked={violator === party.role}
                onChange={() => {
                  setViolator(party.role);
                  const options = handoverMeasures(party.role, action);
                  setHandoverMeasure(options.length === 1 ? options[0] : "");
                }} />
              {handoverRoles[party.role]} · {party.name}
            </label>)}
          </fieldset>}
          {violationFound && violator && <label>
            Biện pháp áp dụng *
            <select required value={handoverMeasure} disabled={busy} onChange={event => setHandoverMeasure(event.target.value)}>
              <option value="" disabled>Chọn biện pháp</option>
              {measureOptions.map(value => <option key={value} value={value}>{handoverMeasureLabels[value]}</option>)}
            </select>
            {handoverMeasure && <small>{handoverMeasureHelp[handoverMeasure]}</small>}
            {violator === "CLAIMANT" && action !== "HANDOVER_REOPEN" && <small>Chỉ từ chối được yêu cầu nhận đồ khi chọn "{handoverActionLabel("HANDOVER_REOPEN", data)}".</small>}
          </label>}
          {violationFound && <p className="rr-callout">Nếu có hành vi đòi tiền, đe dọa hoặc vi phạm nghiêm trọng, hãy đình chỉ tài khoản thêm tại Quản lý tài khoản.</p>}
        </>}
        {isKeepApproval && <>
          <fieldset className="rr-decision-choice" disabled={busy}>
            <legend>Căn cứ giữ người đã duyệt *</legend>
            {Object.entries(appealFindings).map(([value, label]) => <label key={value}>
              <input type="radio" name="appealFinding" value={value} required checked={appealFinding === value}
                onChange={() => setAppealFinding(value)} />
              {label}
            </label>)}
          </fieldset>
          {appealFinding === "INSUFFICIENT_EVIDENCE" && <p className="rr-callout">
            Giữ nguyên người được chấp thuận và lưu kết luận cho các báo cáo đang mở cùng lần duyệt. Người đủ điều kiện vẫn có thể gửi tranh chấp trong thời hạn đã thông báo.
          </p>}
          {appealFinding === "INVALID_CLAIM" && <p className="rr-callout">
            Bác yêu cầu của người gửi báo cáo này và chặn tài khoản đó gửi lại yêu cầu trên bài đăng. Các báo cáo còn mở trong vụ việc vẫn cần được xem xét.
          </p>}
        </>}
        {!isKeepApproval && warning && <p className="rr-callout">{warning}</p>}
        {candidates.length > 0 && <fieldset className="rr-batch-selection">
          <legend>Áp dụng cho báo cáo cùng sự việc</legend>
          <p>Mặc định chỉ kết luận báo cáo #{data.report.report_id}. Chỉ chọn thêm sau khi đã đối chiếu từng nội dung và bằng chứng. Các báo cáo mới gửi sau này không tự nhận kết luận này.</p>
          {candidates.map(r => <label className="rr-check" key={r.report_id}>
            <input type="checkbox" disabled={busy || (!selected.includes(r.report_id) && selected.length>=19)} checked={selected.includes(r.report_id)} onChange={e => {setSelected(old => e.target.checked ? [...old,r.report_id] : old.filter(id => id!==r.report_id)); setSameIncident(false);}}/>
            <span><strong>#{r.report_id} · {r.reason_label_snapshot || labels[r.kind]}</strong><br/>{r.description}<br/><a href={`/admin/reports/${r.report_id}`} target="_blank" rel="noreferrer">Mở bằng chứng trong tab mới</a></span>
          </label>)}
          {selected.length>0 && <label className="rr-check"><input type="checkbox" required checked={sameIncident} onChange={e => setSameIncident(e.target.checked)}/>Tôi đã đối chiếu bằng chứng và xác nhận {selected.length+1} báo cáo này cùng sự việc, cùng kết luận. Kết quả được lưu và thông báo riêng cho từng báo cáo.</label>}
        </fieldset>}
        {accountAction && (
          <p>Tài khoản được báo cáo <strong>{data.current.account?.full_name || `#${data.report.reported_account_id}`}</strong></p>
        )}
        {isRecoveryRequest && <label>
          Người đang giữ món đồ *
          <select required value={holder} onChange={event => setHolder(event.target.value)} disabled={busy}>
            <option value="">Chọn người cần phản hồi về thu hồi</option>
            {(data.current.participants || []).map(person => <option key={person.id} value={person.id}>{person.full_name}</option>)}
          </select>
        </label>}
        <label>
          {officeConclusion ? "Lời nhắn gửi người báo cáo" : action === "HANDOVER_VERIFY_HOLDER" ? "Việc quản lý phụ trách cần xác minh" : "Nội dung gửi cho người liên quan"}{" "}
          *
          <textarea
            autoFocus={!structured && !outcome && !isKeepApproval}
            required
            maxLength={5000}
            rows={3}
            value={conclusion}
            onChange={(e) => setConclusion(e.target.value)}
            placeholder={officeConclusion ? "Vui lòng nêu kết quả xác minh và hướng xử lý nếu có." : "Nêu kết quả rõ ràng, không đưa thông tin riêng tư của người khác vào kết luận."}
          />
          {finding === "OFFICE_ISSUE_CONFIRMED" && <small>Sagasu sẽ gửi lời nhắn qua email nếu người báo cáo đã bật thông báo email.</small>}
        </label>
        {isWrongRecipientDecision && <label className="rr-check">
          <input
            type="checkbox"
            required
            checked={wrongRecipientVerified}
            onChange={(event) => setWrongRecipientVerified(event.target.checked)}
          />
          Tôi đã đối chiếu căn cứ và xác nhận người được duyệt không phải chủ món đồ.
        </label>}
        {requiresCustody && (
          <label className="rr-check">
            <input
              type="checkbox"
              required
              checked={custodyVerified}
              onChange={(e) => setCustody(e.target.checked)}
            />
            {officeHandover && confirmingCorrection ? "Tôi đã đối chiếu biên bản với tài liệu liên quan và xác minh kết quả khắc phục với văn phòng và người nhận."
              : confirmingCorrection ? (data.report.reason_code === "HANDOVER_WRONG_ITEM" ? "Đã xác minh người nhận đang giữ đúng món và đã đối chiếu việc trả lại món giao nhầm, nếu có." : "Đã đối chiếu danh sách phụ kiện và xác minh người nhận đã nhận đủ.")
              : action === "HANDOVER_COMPLETED" ? "Đã đối chiếu căn cứ xác nhận đúng món đồ và đúng người nhận."
              : requiresRecoveryCheck
              ? "Đã xác minh tình trạng món đồ và có đủ căn cứ áp dụng kết quả bàn giao này."
              : "Đã xác minh đồ đang ở người giữ và có thể tiến hành theo quyết định này."}
          </label>
        )}
        {(officeConclusion || batchActions.includes(decision) || [
          "HANDOVER_UNVERIFIED",
          "HANDOVER_COMPLETED",
          "HANDOVER_CONTINUE",
          "HANDOVER_RETRY",
          "HANDOVER_REOPEN",
          "APPEAL_KEEP",
          "APPEAL_WRONG_RECIPIENT",
        ].includes(decision)) && unresolvedInquiries.length > 0 && (
            <p className="rr-callout">
              {overdue ? "Đã quá hạn bổ sung thông tin. Hãy kết luận dựa trên căn cứ hiện có."
                : "Còn yêu cầu bổ sung đang chờ phản hồi. Bạn có thể lưu kết luận dựa trên căn cứ hiện có nếu đã đủ thông tin."}
            </p>
          )}
        <ErrorBox>{error}</ErrorBox>
        <footer className="rr-actions">
          <button type="button" disabled={busy} onClick={onClose}>
            Quay lại
          </button>
          <button
            type="submit"
            className="rr-primary"
            disabled={cannotSubmit}
          >
            {busy ? "Đang lưu…" : isWrongRecipientDecision ? "Xác nhận mở lại xét duyệt"
              : isKeepApproval ? labels.APPEAL_KEEP
              : action === "HANDOVER_CORRECTION" ? "Gửi yêu cầu cho hai bên" : structured || outcomes.includes(action) ? "Xác nhận kết luận" : "Xác nhận xử lý"}
          </button>
        </footer>
      </form>
    </Dialog>
  );
}
