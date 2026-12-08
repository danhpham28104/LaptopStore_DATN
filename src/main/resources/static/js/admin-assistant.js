/* [DEMO-5B] Giao diện trợ lý kinh doanh. Mọi nội dung từ server hiển thị bằng textContent (tên sản phẩm/khuyến mãi là dữ liệu, không phải HTML). */
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const log = $('log'), form = $('askForm'), input = $('question'), sendBtn = $('sendBtn');
  const meta = n => { const m = document.querySelector(`meta[name="${n}"]`); return (m && m.content) || (n === '_csrf_header' ? 'X-CSRF-TOKEN' : ''); };
  const STARTERS = window.ASSISTANT_STARTERS || [];
  const MORE = ['So sánh doanh thu tháng này với tháng trước', 'Tôi nên ưu tiên kiểm tra sản phẩm nào?', 'Có đơn nào đang chờ đối soát không?'];
  const ICON = { danger: 'exclamation-octagon-fill', warning: 'exclamation-triangle-fill', info: 'info-circle-fill', success: 'check-circle-fill' };
  const TIMEOUT_MS = 25000;
  let busy = false, previousIntent = null, session = 0;

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.textContent = text;
    return e;
  }
  function icon(name) { return el('i', 'bi bi-' + name); }

  function bubble(kind) {
    const row = el('div', 'as-msg ' + kind);
    if (kind !== 'me') { const a = el('div', 'ava'); a.setAttribute('aria-hidden', 'true'); a.append(icon(kind === 'err' ? 'exclamation-lg' : 'robot')); row.append(a); }
    const b = el('div', 'as-bubble');
    row.append(b);
    log.append(row);
    return b;
  }
  let quiet = false; // đang dựng lại lịch sử: không cuộn theo từng tin
  function toBottom() { if (!quiet) log.scrollTop = log.scrollHeight; }
  function toTopOf(b) { if (!quiet) log.scrollTop = Math.max(0, b.parentElement.offsetTop - log.offsetTop - 70); } // câu trả lời dài: đọc từ đầu

  /** Thời gian gửi/nhận. Đặt bằng thuộc tính nên không lẫn vào nội dung khi sao chép. */
  function stamp(b, at) {
    const d = at ? new Date(at) : new Date(), two = n => String(n).padStart(2, '0'), today = d.toDateString() === new Date().toDateString();
    b.dataset.time = two(d.getHours()) + ':' + two(d.getMinutes()) + (today ? '' : ' ' + two(d.getDate()) + '/' + two(d.getMonth() + 1));
    return b;
  }

  function button(cls, text) {
    const c = el('button', cls, text);
    c.type = 'button';
    c.disabled = busy;
    c.addEventListener('click', () => ask(text));
    return c;
  }
  function chips(list) {
    const w = el('div', 'as-chips');
    list.forEach(s => w.append(button('as-chip', s)));
    return w;
  }

  function table(t) {
    const w = el('div', 'as-table-wrap'), tb = el('table'), hr = el('tr'), body = el('tbody'), head = el('thead');
    tb.append(el('caption', '', t.title));
    t.columns.forEach((c, i) => hr.append(el('th', t.numeric[i] ? 'n' : '', c)));
    head.append(hr);
    t.rows.forEach(r => { const tr = el('tr'); r.forEach((v, i) => tr.append(el('td', t.numeric[i] ? 'n' : '', v))); body.append(tr); });
    tb.append(head, body);
    w.append(tb);
    return w;
  }

  function render(a, at) {
    const b = stamp(bubble('bot'), at), tags = el('div', 'as-tags');
    tags.append(el('span', 'as-tag', a.intentLabel));
    if (a.period) tags.append(el('span', 'as-tag period', '📅 ' + a.period.label + ' · ' + a.period.text));
    if (a.understoodBy === 'GEMINI') tags.append(el('span', 'as-tag gemini', '✨ Gemini hiểu câu hỏi'));
    b.append(tags, el('div', 'as-text', a.answer));

    let facts = null;
    if (a.metrics.length || a.tables.length) {
      const f = facts = el('div', 'as-block fact');
      const h = el('h6'); h.append(icon('database-check'), ' Số liệu từ hệ thống'); f.append(h);
      if (a.metrics.length) {
        const g = el('div', 'as-metrics');
        a.metrics.forEach(m => { const x = el('div', 'as-metric'); x.append(el('div', 'l', m.label), el('div', 'v', m.display)); g.append(x); });
        f.append(g);
      }
      a.tables.forEach(t => f.append(table(t)));
      b.append(f);
    }
    if (a.insights.length) {
      const t = el('div', 'as-block tip');
      const h = el('h6'); h.append(icon('lightbulb'), ' Gợi ý của trợ lý (suy ra từ số liệu)'); t.append(h);
      a.insights.forEach(i => { const r = el('div', 'as-tip ' + i.level); r.append(icon(ICON[i.level] || 'dot'), el('span', '', i.text)); t.append(r); });
      if (a.intent === 'PRIORITIES' && facts) facts.before(t); else b.append(t);
    }
    if (a.notes.length) { const n = el('ul', 'as-notes'); a.notes.forEach(x => n.append(el('li', '', x))); b.append(n); }
    if (a.source) {
      const f = el('div', 'as-foot');
      f.append(el('span', '', '🕒 ' + new Date(a.asOf).toLocaleString('vi-VN')), el('span', '', 'Nguồn: ' + a.source));
      a.links.forEach(l => { const k = el('a', '', l.label + ' ↗'); if (l.href.startsWith('/admin')) k.href = l.href; k.target = '_blank'; k.rel = 'noopener'; f.append(k); });
      b.append(f);
    }
    if (a.suggestions.length) b.append(chips(a.suggestions));
    toTopOf(b);
  }

  function error(text, question) {
    const b = bubble('err');
    b.append(el('div', 'as-text', text));
    if (question) { const r = el('button', 'btn btn-sm btn-outline-danger mt-2', 'Thử lại'); r.type = 'button'; r.addEventListener('click', () => ask(question)); b.append(r); }
    toBottom();
  }

  function setBusy(on) {
    busy = on;
    sendBtn.disabled = on;
    document.querySelectorAll('.as-chip, .as-quick, .as-busy, .as-ai').forEach(c => { c.disabled = on; });
    if (!on) input.focus({ preventScroll: true });
  }

  function refreshStatus() {
    fetch('/admin/api/assistant/status', { headers: { Accept: 'application/json' } }).then(r => r.ok ? r.json() : null).then(s => {
      if (!s) return;
      $('aiStatusText').textContent = s.label;
      $('aiStatus').className = 'as-status ' + (!s.configured ? 'off' : s.lastResult === 'FAILED' ? 'warn' : 'on');
    }).catch(() => {});
  }

  async function ask(text) {
    const question = text.trim();
    if (!question) { input.focus(); return; }
    if (busy) { hint('Trợ lý đang xử lý yêu cầu trước, vui lòng đợi một chút…'); return; }
    const mine = session;
    stamp(bubble('me')).textContent = question;
    input.value = '';
    grow();
    const wait = bubble('bot'), dots = el('span', 'as-dots');
    dots.append(el('span'), el('span'), el('span'));
    wait.append(dots, el('span', 'small text-muted', ' Đang đọc số liệu…'));
    toBottom();
    setBusy(true);
    const abort = new AbortController(), timer = setTimeout(() => abort.abort(), TIMEOUT_MS);
    let show;
    try {
      const r = await fetch('/admin/api/assistant/ask', {
        method: 'POST', signal: abort.signal, redirect: 'manual',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json', [meta('_csrf_header')]: meta('_csrf') },
        body: JSON.stringify({ question, previousIntent })
      });
      if (r.ok) {
        const a = await r.json();
        previousIntent = a.intent;
        show = () => { render(a); if (a.intent === 'ANALYSIS' || a.intent === 'STRATEGY') openAnalysis(a, question); };
      } else if (r.type === 'opaqueredirect' || r.status === 401 || r.status === 403) {
        show = () => error('Phiên đăng nhập đã hết hạn hoặc tài khoản không có quyền. Vui lòng tải lại trang và đăng nhập lại.');
      } else {
        const e = await r.json().catch(() => ({}));
        show = () => error(e.message || 'Trợ lý gặp lỗi. Vui lòng thử lại sau.', question);
      }
    } catch (e) {
      show = () => error(e.name === 'AbortError' ? 'Máy chủ phản hồi quá lâu. Vui lòng thử lại.' : 'Không kết nối được máy chủ. Vui lòng kiểm tra mạng và thử lại.', question);
    } finally {
      clearTimeout(timer);
    }
    setBusy(false);
    if (mine !== session) return; // người dùng đã xóa hội thoại trong lúc chờ
    wait.parentElement.remove();
    try { show(); } catch (e) { console.error(e); error('Không hiển thị được câu trả lời. Vui lòng thử lại hoặc tải lại trang.', question); }
    refreshStatus();
  }

  const hintEl = $('hint'), hintText = hintEl.textContent;
  let hintTimer;
  function hint(t) { hintEl.textContent = t; hintEl.classList.add('on'); clearTimeout(hintTimer); hintTimer = setTimeout(() => { hintEl.textContent = hintText; hintEl.classList.remove('on'); }, 4000); }

  function grow() { input.style.height = 'auto'; input.style.height = Math.min(input.scrollHeight + 2, 140) + 'px'; }

  function welcome() {
    log.replaceChildren();
    previousIntent = null;
    session++;
    const b = bubble('bot');
    b.append(el('div', 'as-text', 'Xin chào! Tôi trả lời các câu hỏi về doanh thu, sản phẩm bán chạy, tồn kho, đơn hàng và khuyến mãi bằng số liệu thật của cửa hàng. Bạn muốn biết điều gì?'), chips(STARTERS));
    const more = chips(MORE); // màn hình hẹp không có cột "Câu hỏi nhanh"
    more.classList.add('as-more');
    b.append(more);
  }

  function openAnalysis(a, question) { // [5B+] câu hỏi phân tích mở: hệ thống trả số liệu trước, rồi mời dùng Gemini
    document.dispatchEvent(new CustomEvent('assistant:analysis', { detail: { mode: a.intent, period: 'CUSTOM', from: a.period.from, to: a.period.to, question } }));
  }
  // ───────── lịch sử trong phiên đăng nhập (lưu ở máy chủ; trình duyệt không giữ gì) ─────────
  const renderers = {
    USER: (text, at) => { stamp(bubble('me'), at).textContent = text; },
    ANSWER: (a, at) => { render(a, at); previousIntent = a.intent; },
    NOTICE: (text, at) => { stamp(bubble('err'), at).append(el('div', 'as-text', text)); }
    // PREVIEW và REPORT do admin-analysis.js thêm vào
  };
  let polling = false;

  function draw(h) {
    welcome();
    quiet = true;
    if (h.trimmed) log.append(el('div', 'as-trimmed', 'Các tin nhắn cũ nhất đã được bỏ bớt.'));
    h.entries.forEach(e => {
      try { if (!renderers[e.kind]) throw new Error('chưa có bộ hiển thị ' + e.kind); renderers[e.kind](e.data, e.at); }
      catch (x) { console.error(x); stamp(bubble('err'), e.at).append(el('div', 'as-text', 'Không hiển thị lại được một nội dung. Nội dung vẫn còn trong phiên, hãy tải lại trang.')); }
    });
    quiet = false;
    const mine = log.querySelectorAll('.as-msg.me'), last = mine[mine.length - 1];
    if (last) { log.style.scrollBehavior = 'auto'; log.scrollTop = Math.max(0, last.offsetTop - log.offsetTop - 12); log.style.scrollBehavior = ''; }
  }

  async function loadHistory() {
    const abort = new AbortController(), timer = setTimeout(() => abort.abort(), 10000);
    try {
      const r = await fetch('/admin/api/assistant/history', { headers: { Accept: 'application/json' }, cache: 'no-store', redirect: 'manual', signal: abort.signal });
      if (r.ok) return await r.json();
      const e = new Error('history');
      e.denied = r.type === 'opaqueredirect' || r.status === 401 || r.status === 403;
      throw e;
    } finally { clearTimeout(timer); }
  }

  /** Mở trang, F5, Back/Forward: dựng lại đúng những gì đã có. Còn việc đang chạy dở (Gemini chưa trả lời xong) thì chờ rồi dựng lại. */
  async function restore() {
    polling = false;
    setBusy(true);
    let h;
    try { h = await loadHistory(); } catch (e) {
      welcome();
      setBusy(false);
      error(e.denied ? 'Phiên đăng nhập đã hết hạn hoặc tài khoản không có quyền. Vui lòng tải lại trang và đăng nhập lại.' : 'Chưa tải lại được hội thoại trước đó. Bạn vẫn hỏi được câu mới; tải lại trang để thử lại.');
      return;
    }
    draw(h);
    if (!h.pending.length) { setBusy(false); return; }
    const mine = session, p = h.pending[0], wait = bubble('bot'), dots = el('span', 'as-dots');
    if (p.question) { const q = stamp(bubble('me'), p.since); q.textContent = p.question; log.insertBefore(q.parentElement, wait.parentElement); }
    dots.append(el('span'), el('span'), el('span'));
    wait.append(dots, el('span', 'small text-muted', ' ' + p.label));
    toBottom();
    polling = true;
    for (let i = 0; i < 60 && polling && mine === session; i++) {
      await new Promise(r => setTimeout(r, 2000));
      if (!polling || mine !== session) return;
      try { h = await loadHistory(); } catch (e) { continue; }
      if (!polling || mine !== session) return;
      if (!h.pending.length) { polling = false; draw(h); setBusy(false); refreshStatus(); return; }
    }
    if (mine === session) { polling = false; wait.parentElement.remove(); setBusy(false); error('Yêu cầu trước chưa có kết quả. Vui lòng tải lại trang sau ít phút.'); }
  }

  async function clearChat() {
    const b = $('clearBtn');
    b.disabled = true;
    try {
      const r = await fetch('/admin/api/assistant/history', { method: 'DELETE', redirect: 'manual', headers: { Accept: 'application/json', [meta('_csrf_header')]: meta('_csrf') } });
      if (!r.ok) throw new Error(r.status);
      const waiting = polling;
      polling = false;
      welcome();
      if (waiting) setBusy(false);
    } catch (e) {
      error('Chưa xóa được hội thoại. Vui lòng tải lại trang rồi thử lại.');
    } finally { b.disabled = false; }
  }

  form.addEventListener('submit', e => { e.preventDefault(); ask(input.value); });
  input.addEventListener('keydown', e => { if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && e.keyCode !== 229) { e.preventDefault(); ask(input.value); } }); // 229: đang gõ dấu (Unikey/IME)
  input.addEventListener('input', grow);
  $('clearBtn').addEventListener('click', clearChat);
  window.addEventListener('pageshow', e => { if (e.persisted) restore(); }); // Back/Forward lấy trang từ bộ nhớ đệm: đọc lại để không hiện nội dung của phiên đã đăng xuất
  STARTERS.concat(MORE).forEach(s => $('quick').append(button('as-quick', s)));
  welcome();
  window.Assistant = { ready: true, renderers, stamp, el, icon, bubble, render, table, error, hint, toTopOf, toBottom, setBusy, meta, refreshStatus, isBusy: () => busy, session: () => session };
  restore();
})();
