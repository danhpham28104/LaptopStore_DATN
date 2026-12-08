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
  function toBottom() { log.scrollTop = log.scrollHeight; }
  function toTopOf(b) { log.scrollTop = Math.max(0, b.parentElement.offsetTop - log.offsetTop - 70); } // câu trả lời dài: đọc từ đầu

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

  function render(a) {
    const b = bubble('bot'), tags = el('div', 'as-tags');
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
    bubble('me').textContent = question;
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
  form.addEventListener('submit', e => { e.preventDefault(); ask(input.value); });
  input.addEventListener('keydown', e => { if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && e.keyCode !== 229) { e.preventDefault(); ask(input.value); } }); // 229: đang gõ dấu (Unikey/IME)
  input.addEventListener('input', grow);
  $('clearBtn').addEventListener('click', welcome);
  STARTERS.concat(MORE).forEach(s => $('quick').append(button('as-quick', s)));
  welcome();
  window.Assistant = { ready: true, el, icon, bubble, render, table, error, hint, toTopOf, toBottom, setBusy, meta, refreshStatus, isBusy: () => busy, session: () => session };
})();
