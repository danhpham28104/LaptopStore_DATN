/* [DEMO-5B+] Phân tích kinh doanh bằng Gemini: xem trước → đồng ý → gửi → hiển thị. Mọi nội dung hiển thị bằng textContent; không lưu gì ở trình duyệt. */
(() => {
  'use strict';
  const A = window.Assistant;
  if (!A || !A.ready) return; // khung chat chưa chạy được: chốt chặn trong trang đã báo lỗi, không chồng thêm lỗi thứ hai
  const { el, icon } = A;
  const PERIODS = { THIS_MONTH: 'Tháng này', LAST_30: '30 ngày gần nhất', LAST_7: '7 ngày gần nhất', LAST_MONTH: 'Tháng trước', THIS_QUARTER: 'Quý này' };
  let closeOpenCard = null; // bản xem trước mới làm bản cũ hết hiệu lực
  const TYPE = { FACT: ['fact', 'Dữ kiện'], INFERENCE: ['inf', 'Nhận định của AI'], RECOMMENDATION: ['rec', 'Đề xuất của AI'] };
  const PRIORITY = { HIGH: ['high', 'Ưu tiên cao'], MEDIUM: ['mid', 'Ưu tiên vừa'], LOW: ['low', 'Ưu tiên thấp'] };
  const ICONS = { EXECUTIVE_SUMMARY: 'clipboard-data', REVENUE_PROFIT: 'cash-coin', PRODUCTS: 'laptop', INVENTORY: 'box-seam', RISKS: 'exclamation-triangle', OPPORTUNITIES: 'lightbulb', STRATEGY: 'signpost-split' };

  async function post(path, body, timeoutMs) {
    const abort = new AbortController(), timer = setTimeout(() => abort.abort(), timeoutMs);
    try {
      const r = await fetch('/admin/api/assistant/analysis/' + path, {
        method: 'POST', signal: abort.signal, redirect: 'manual',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json', [A.meta('_csrf_header')]: A.meta('_csrf') }, body: JSON.stringify(body)
      });
      const j = await r.json().catch(() => null);
      if (r.ok && j) return j;
      throw new Error((j && j.code && j.message) || (j && j.status === 429 && j.message) || (r.type === 'opaqueredirect' || r.status === 401 || r.status === 403
        ? 'Phiên đăng nhập đã hết hạn hoặc tài khoản không có quyền. Vui lòng tải lại trang.' : 'Máy chủ gặp lỗi. Vui lòng thử lại sau.'));
    } catch (e) {
      if (e.name === 'AbortError') throw new Error('Máy chủ phản hồi quá lâu. Vui lòng thử lại.');
      if (e instanceof TypeError) throw new Error('Không kết nối được máy chủ.');
      throw e;
    } finally { clearTimeout(timer); }
  }

  function btn(cls, text, fn) { const b = el('button', 'btn btn-sm as-busy ' + cls, text); b.type = 'button'; b.addEventListener('click', fn); return b; }
  function heading(i, text) { const h = el('h6'); h.append(icon(i), ' ' + text); return h; }
  function list(items, cls) { const u = el('ul', cls); items.forEach(x => u.append(el('li', '', x))); return u; }
  function head(p) {
    const t = el('div', 'as-tags');
    t.append(el('span', 'as-tag gemini', p.modeLabel), el('span', 'as-tag period', '📅 ' + p.period.label + ' · ' + p.period.text));
    return t;
  }
  function wait(text) {
    const b = A.bubble('bot'), d = el('span', 'as-dots'), s = el('span', 'small text-muted', ' ' + text), t0 = Date.now();
    d.append(el('span'), el('span'), el('span'));
    b.append(d, s);
    A.toBottom();
    const tick = setInterval(() => { s.textContent = ' ' + text + ' ' + Math.round((Date.now() - t0) / 1000) + ' giây'; }, 1000);
    return () => { clearInterval(tick); b.parentElement.remove(); };
  }
  function problem(text, again) {
    const b = A.bubble('err');
    b.append(el('div', 'as-text', text));
    if (again) { const r = btn('btn-outline-danger mt-2', 'Thử lại', again); b.append(r); }
    A.toBottom();
  }

  // ───────── bước 1: xem trước ─────────
  async function preview(q) {
    if (A.isBusy()) { A.hint('Trợ lý đang xử lý yêu cầu trước, vui lòng đợi một chút…'); return; }
    const mine = A.session();
    A.setBusy(true);
    const done = wait('Đang tổng hợp số liệu…');
    let p, err;
    try { p = await post('preview', q, 25000); } catch (e) { err = e.message; }
    done();
    A.setBusy(false);
    if (mine !== A.session()) return;
    if (err) { problem(err, () => preview(q)); return; }
    if (closeOpenCard) closeOpenCard('Đã thay bằng bản xem trước mới hơn.');
    closeOpenCard = null;
    safely(() => consent(p, q), () => preview(q));
  }

  function safely(fn, again) { try { fn(); } catch (e) { console.error(e); problem('Không hiển thị được kết quả. Vui lòng thử lại hoặc tải lại trang.', again); } }

  function periodPicker(q) {
    const w = el('label', 'an-period', 'Kỳ phân tích: '), s = el('select', 'form-select form-select-sm as-busy');
    if (!PERIODS[q.period]) { const o = el('option', '', 'Theo câu hỏi'); o.value = q.period; s.append(o); }
    Object.keys(PERIODS).forEach(k => { const o = el('option', '', PERIODS[k]); o.value = k; s.append(o); });
    s.value = q.period;
    s.addEventListener('change', () => preview({ ...q, period: s.value, replace: true }));
    w.append(s);
    return w;
  }

  const readable = p => p.payload && p.sending.length > 0 && p.sending.every(x => String(x.label || '').trim() && String(x.value || '').trim());

  /** Mỗi chỉ số là một dòng chữ liền "tên: giá trị", gom theo nhóm: đọc được và sao chép ra đâu cũng không thành dòng trống. */
  function sendingList(items) {
    const w = el('div', 'an-sending'), groups = new Map();
    items.forEach(x => { if (!groups.has(x.group)) groups.set(x.group, []); groups.get(x.group).push(x); });
    groups.forEach((list, name) => {
      w.append(el('div', 'an-group', name));
      const u = el('ul');
      list.forEach(x => { const li = el('li', '', x.label + ': '); li.append(el('b', '', x.value)); if (x.when) li.append(el('span', 'text-muted', ' (' + x.when + ')')); u.append(li); });
      w.append(u);
    });
    return w;
  }

  function facts(b, p) {
    const f = el('div', 'as-block fact'), g = el('div', 'as-metrics');
    p.kpi.forEach(m => { const x = el('div', 'as-metric'); x.append(el('div', 'l', m.label), el('div', 'v', m.display)); g.append(x); });
    f.append(heading('database-check', 'Số liệu từ hệ thống'), g);
    b.append(f);
    if (p.limits.length) { const l = el('div', 'as-block tip'); l.append(heading('info-circle', 'Giới hạn của dữ liệu'), list(p.limits, 'an-list')); b.append(l); }
  }

  const STATES = { WAITING: 'Bản xem trước này chưa gửi đi đâu. Muốn Gemini phân tích, hãy bấm nút phân tích lại để lấy số liệu mới.', SENT: 'Bạn đã đồng ý gửi số liệu tổng hợp này cho Gemini.', DECLINED: 'Bạn đã chọn không gửi số liệu ra ngoài.' };
  /** Bản xem trước trong lịch sử: chỉ để đọc. Không có vé nên không gửi lại được, và không hỏi đồng ý lần nữa. */
  function oldPreview(p, at) {
    const b = A.stamp(A.bubble('bot'), at);
    b.append(head(p), el('div', 'as-text', STATES[p.state] || p.reason));
    facts(b, p);
  }

  function consent(p, q) {
    const b = A.bubble('bot'), picker = periodPicker(q);
    b.append(head(p), picker);
    b.append(el('div', 'as-text', p.token ? 'Đây là số liệu hệ thống vừa tính. Xem lại, rồi đồng ý hoặc từ chối gửi cho Gemini ở cuối khung này.' : p.reason));
    facts(b, p);
    if (!p.token) {
      const row = el('div', 'an-row'), own = btn('btn-outline-secondary', 'Xem báo cáo do hệ thống lập', () => system(p, 'UNAVAILABLE', p.reason));
      closeOpenCard = () => picker.remove();
      row.append(own);
      b.append(row);
      A.toTopOf(b);
      return;
    }
    const c = el('div', 'as-block an-consent');
    c.append(heading('shield-lock', 'Những gì sẽ gửi cho Gemini (Google)'));
    c.append(el('div', 'small', 'Chỉ số liệu tổng hợp, tiền làm tròn tới triệu đồng, gửi tới model ' + p.model + '. Nếu khóa Gemini thuộc gói miễn phí, Google có thể dùng nội dung gửi lên để cải thiện sản phẩm.'));
    if (!readable(p)) { // không xem được rõ thì không cho gửi
      c.append(el('div', 'text-danger fw-bold mt-2', 'Bản xem trước không đầy đủ nên không cho gửi. Vui lòng bấm phân tích lại.'));
      b.append(c);
      A.toTopOf(b);
      return;
    }
    const d = el('details', 'an-details');
    d.open = true; // Admin phải thấy được từng dòng trước khi đồng ý, không cần bấm thêm
    d.append(el('summary', '', 'Từng dòng sẽ gửi (' + p.sending.length + ')'), sendingList(p.sending));
    const d2 = el('details', 'an-details');
    d2.append(el('summary', '', 'Xem nguyên văn (JSON)'), el('pre', 'an-json', JSON.stringify(JSON.parse(p.payload), null, 1)));
    const d3 = el('details', 'an-details');
    d3.append(el('summary', '', 'Những gì KHÔNG bao giờ gửi'), list(p.withheld, 'an-list'));
    c.append(d, d2, d3);
    const lab = el('label', 'an-check'), ok = el('input');
    ok.type = 'checkbox';
    lab.append(ok, el('span', '', 'Tôi đồng ý gửi các số liệu tổng hợp trên cho Gemini, chỉ cho lần phân tích này.'));
    const send = btn('an-send', 'Gửi và phân tích', () => { if (!ok.checked || A.isBusy()) return; lock('Đã đồng ý gửi lúc ' + new Date().toLocaleTimeString('vi-VN') + '.'); run(p, q); });
    send.disabled = true;
    send.classList.remove('as-busy'); // chỉ mở khi đã tích đồng ý, không mở theo trạng thái bận
    ok.addEventListener('change', () => { send.disabled = !ok.checked; });
    const own = btn('btn-outline-secondary', 'Không gửi – xem báo cáo hệ thống', () => { lock('Bạn đã chọn không gửi số liệu ra ngoài.'); system(p, 'DECLINED', 'Đã chọn không gửi cho Gemini.'); });
    const row = el('div', 'an-row');
    row.append(send, own);
    c.append(lab, row);
    b.append(c);
    function lock(text) { closeOpenCard = null; picker.remove(); lab.remove(); row.replaceChildren(el('span', 'small text-muted', text)); }
    closeOpenCard = lock;
    A.toTopOf(b);
  }

  // ───────── bước 2: gửi ─────────
  async function run(p, q) {
    const mine = A.session();
    A.setBusy(true);
    const done = wait('Gemini đang phân tích…');
    let r, err;
    try { r = await post('run', { token: p.token, consent: true }, 90000); } catch (e) { err = e.message; }
    done();
    A.setBusy(false);
    A.refreshStatus();
    if (mine !== A.session()) return;
    if (r && r.status === 'DONE') { safely(() => report(r), () => preview(q)); return; }
    if (r) failed(r, p, q); else problem(err, () => preview(q));
  }

  function failed(r, p, q) {
    const b = A.bubble('err'), row = el('div', 'an-row');
    b.append(el('div', 'as-text', 'Gemini chưa phân tích được: ' + r.message + ' Không có nhận định AI nào được tạo.'));
    row.append(btn('btn-outline-danger', r.retryable ? 'Thử lại' : 'Xem trước lại', e => { e.currentTarget.disabled = true; if (A.isBusy()) return; r.retryable ? run(p, q) : preview(q); }));
    row.append(btn('btn-outline-secondary', 'Xem báo cáo hệ thống', () => system(p, 'FAILED', 'Gemini chưa phân tích được.')));
    b.append(row);
    A.toBottom();
  }

  async function system(p, reason, why) {
    if (A.isBusy()) return;
    const mine = A.session();
    A.setBusy(true);
    let a = null;
    try { a = await post('system-report', { reason }, 15000); } catch (e) { /* vẫn xem được báo cáo đã có sẵn, chỉ không vào lịch sử */ }
    A.setBusy(false);
    if (mine !== A.session()) return;
    if (a) A.render(a); else A.render({ ...p.report, answer: why + ' Báo cáo dưới đây do hệ thống lập, không có phân tích của AI.\n\n' + p.report.answer });
  }

  // ───────── kết quả ─────────
  function text(segs, cls) {
    const s = el('span', cls);
    segs.forEach(x => { if (!x.metric) s.append(x.text); else { const n = el('span', x.hint === 'Sản phẩm' ? 'an-prod' : 'an-num', x.text); n.title = 'Số liệu hệ thống: ' + x.hint; s.append(n); } });
    return s;
  }
  function pill(map, key) { const [c, t] = map[key] || ['mid', key]; return el('span', 'an-pill ' + c, t); }
  function evidence(list) {
    const d = el('div', 'an-ev');
    if (!list.length) return d;
    d.append(el('b', '', 'Căn cứ: '));
    list.forEach((e, i) => d.append((i ? ' · ' : '') + e.label + ': ', el('span', 'an-num', e.value), ' (' + e.when + ')'));
    return d;
  }
  function section(i, title) { const s = el('section', 'an-sec'), h = el('h5'); h.append(icon(i), ' ' + title); s.append(h); return s; }

  function actions(items) {
    const w = el('div', 'an-acts');
    items.forEach(a => {
      const c = el('div', 'an-act'), top = el('div', 'an-top');
      top.append(el('span', 'an-when', a.timing), pill(PRIORITY, a.priority));
      c.append(top, text(a.action, 'an-do'));
      const line = (k, v) => { if (v.length) { const x = el('div', 'an-kv'); x.append(el('b', '', k + ': '), text(v)); c.append(x); } };
      line('Lý do', a.reason);
      line('KPI theo dõi', a.kpi);
      line('Điều kiện, rủi ro', a.risk);
      c.append(evidence(a.evidence));
      w.append(c);
    });
    return w;
  }

  function plan(items) {
    const w = el('div', 'as-table-wrap an-plan'), t = el('table'), h = el('tr'), b = el('tbody'), th = el('thead'), cols = ['Thời điểm', 'Hành động', 'Lý do', 'Ưu tiên', 'KPI theo dõi', 'Điều kiện, rủi ro'];
    cols.forEach(c => h.append(el('th', '', c)));
    th.append(h);
    items.forEach(a => {
      const r = el('tr'), cells = [el('b', '', a.timing), text(a.action), text(a.reason), pill(PRIORITY, a.priority), text(a.kpi), text(a.risk)];
      cells.forEach((c, i) => { const d = el('td'); d.dataset.label = cols[i]; if (c.textContent) d.append(c); else d.append('–'); r.append(d); });
      b.append(r);
    });
    t.append(th, b);
    w.append(t);
    return w;
  }

  function report(r, at) {
    const b = A.stamp(A.bubble('bot'), at);
    b.classList.add('an-report');
    const tags = head(r);
    tags.append(el('span', 'as-tag gemini', '✨ ' + r.model));
    b.append(tags);
    const key = el('div', 'an-key');
    key.append(el('span', 'an-num', 'Số liệu hệ thống'), ' do Java tính và điền · ', pill(TYPE, 'FACT'), ' ', pill(TYPE, 'INFERENCE'), ' ', pill(TYPE, 'RECOMMENDATION'), ' do Gemini viết');
    b.append(key);

    r.sections.forEach(s => {
      const x = section(ICONS[s.key] || 'dot', s.title);
      if (s.key === 'EXECUTIVE_SUMMARY') x.classList.add('lead-sec');
      s.items.forEach(f => {
        const c = el('div', 'an-find ' + (TYPE[f.type] || ['inf'])[0]), top = el('div', 'an-top');
        top.append(pill(TYPE, f.type), pill(PRIORITY, f.priority));
        c.append(top, text(f.text, 'an-say'));
        if (f.condition.length) { const k = el('div', 'an-kv'); k.append(el('b', '', 'Lưu ý: '), text(f.condition)); c.append(k); }
        c.append(evidence(f.evidence));
        x.append(c);
      });
      b.append(x);
    });
    if (r.now.length) { const x = section('lightning-charge', 'Hành động đề xuất – làm ngay'); x.append(actions(r.now)); b.append(x); }
    if (r.plan.length) { const x = section('calendar-check', 'Kế hoạch hành động tháng tới'); x.append(plan(r.plan)); b.append(x); }
    if (r.scenarios.length) {
      const x = section('diagram-3', 'Kịch bản giả định (không phải dự báo)');
      r.scenarios.forEach(s => { const c = el('div', 'an-find scn'); if (s.name.length) c.append(text(s.name, 'an-do')); const p1 = el('div', 'an-kv'), p2 = el('div', 'an-kv'); p1.append(el('b', '', 'Giả định: '), text(s.assumption)); p2.append(el('b', '', 'Ứng phó: '), text(s.response)); c.append(p1, p2); x.append(c); });
      b.append(x);
    }
    const lim = section('info-circle', 'Giới hạn dữ liệu'), u = list(r.limits, 'an-list');
    r.caveats.forEach(c => { const li = el('li'); li.append(text(c), el('span', 'text-muted', ' (Gemini)')); u.append(li); });
    if (r.rejected) u.append(el('li', 'text-danger-emphasis', 'Hệ thống đã loại ' + r.rejected + ' câu của Gemini: ' + Object.entries(r.rejectedBy || {}).map(([k, n]) => n + ' câu ' + k).join('; ') + '.'));
    lim.append(u);
    b.append(lim);
    const foot = el('div', 'as-foot'), link = el('a', '', 'Đối chiếu trên Dashboard ↗');
    if (r.dashboard.startsWith('/admin')) link.href = r.dashboard;
    link.target = '_blank';
    link.rel = 'noopener';
    foot.append(el('span', '', '🕒 ' + new Date(r.asOf).toLocaleString('vi-VN')), el('span', '', 'AI có thể sai. Hệ thống không tự thực hiện đề xuất nào – bạn là người quyết định.'), link);
    b.append(foot);
    A.toTopOf(b);
  }

  function go(mode, button) {
    if (!A.isBusy()) A.stamp(A.bubble('me')).textContent = button.textContent.trim(); // như một câu hỏi trong hội thoại
    preview({ mode, period: 'LAST_30' });
  }
  const wire = (id, mode) => { const b = document.getElementById(id); b.addEventListener('click', () => go(mode, b)); };
  wire('anAnalysis', 'ANALYSIS');
  wire('anStrategy', 'STRATEGY');
  document.addEventListener('assistant:analysis', e => preview(e.detail));
  A.renderers.PREVIEW = oldPreview;
  A.renderers.REPORT = report;
  window.AssistantAnalysis = true;
})();
