/**
 * Tương tác trang Kho Voucher & Ví Voucher của tôi (/vouchers).
 * Xử lý nhận mã cần nhận trước (CSRF-protected POST /vouchers/{id}/claim) và sao chép mã.
 */
(function () {
  const csrfToken = document.querySelector('meta[name="_csrf"]')?.getAttribute('content') || '';
  const csrfHeader = document.querySelector('meta[name="_csrf_header"]')?.getAttribute('content') || 'X-CSRF-TOKEN';

  const feedbackEl = document.getElementById('voucherPageFeedback');
  const myVouchersContainer = document.getElementById('myVouchersGrid');
  const myVouchersEmpty = document.getElementById('myVouchersEmpty');
  const myVouchersCount = document.getElementById('myVouchersCount');

  function showFeedback(variant, message) {
    if (!feedbackEl) return;
    feedbackEl.className = 'alert alert-' + variant + ' d-flex align-items-center justify-content-between gap-2 mb-4';
    feedbackEl.textContent = message;
    feedbackEl.classList.remove('d-none');
    feedbackEl.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  }

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function renderMyVoucherCard(card) {
    const col = el('div', 'col-12 col-md-6 col-xl-4');
    const wrap = el('div', 'voucher-item-card h-100 d-flex flex-column justify-content-between' + (card.usable ? '' : ' voucher-item-disabled'));
    wrap.dataset.voucherCode = card.code;

    const top = el('div');
    const headerRow = el('div', 'd-flex flex-wrap align-items-center justify-content-between gap-2 mb-2');
    headerRow.appendChild(el('span', 'voucher-code-pill', card.code));

    const badges = el('div', 'd-flex flex-wrap gap-1');
    badges.appendChild(el('span', 'badge bg-primary text-white', 'Đã sở hữu'));
    if (card.visibility === 'PRIVATE') {
      badges.appendChild(el('span', 'badge bg-dark text-white', 'Dành riêng cho bạn'));
    }
    badges.appendChild(el('span', 'badge ' + (card.usable ? 'bg-success-subtle text-success-emphasis border border-success-subtle' : 'bg-secondary-subtle text-secondary-emphasis'), card.statusLabel));
    headerRow.appendChild(badges);
    top.appendChild(headerRow);

    top.appendChild(el('div', 'fs-5 fw-bold text-danger mb-1', card.discountLabel));
    if (card.description) {
      top.appendChild(el('p', 'small text-muted mb-2', card.description));
    }

    const condList = el('ul', 'list-unstyled small text-secondary mb-3 voucher-cond-list');
    const addCond = (icon, label, value) => {
      const li = el('li', 'd-flex align-items-start gap-2 mb-1');
      li.appendChild(el('i', 'bi ' + icon + ' text-primary flex-shrink-0'));
      const span = el('span');
      span.appendChild(document.createTextNode(label + ': '));
      span.appendChild(el('strong', 'text-dark', value));
      li.appendChild(span);
      condList.appendChild(li);
    };
    if (card.maxDiscountText && card.maxDiscountText !== 'Không áp dụng') {
      addCond('bi-shield-check', 'Giảm tối đa', card.maxDiscountText);
    }
    addCond('bi-bag-check', 'Đơn tối thiểu', card.minOrderText);
    addCond('bi-laptop', 'Áp dụng', card.brandName);
    addCond('bi-calendar-event', 'Thời hạn', card.validityText);
    if (card.assignedAtText) {
      addCond('bi-clock-history', 'Lưu vào ví lúc', card.assignedAtText);
    }
    top.appendChild(condList);
    wrap.appendChild(top);

    const footer = el('div', 'd-flex flex-wrap gap-2 pt-2 border-top');
    const copyBtn = el('button', 'btn btn-outline-secondary btn-sm flex-grow-1', 'Sao chép mã');
    copyBtn.type = 'button';
    copyBtn.dataset.copyCode = card.code;
    bindCopyButton(copyBtn);
    footer.appendChild(copyBtn);

    if (card.usable) {
      const useLink = el('a', 'btn btn-primary btn-sm flex-grow-1', 'Dùng ngay');
      useLink.href = '/cart';
      footer.appendChild(useLink);
    }
    wrap.appendChild(footer);
    col.appendChild(wrap);
    return col;
  }

  async function refreshMyVouchers() {
    if (!myVouchersContainer) return;
    try {
      const params = new URLSearchParams(window.location.search);
      const q = params.get('q') || '';
      const res = await fetch('/vouchers/api/center?q=' + encodeURIComponent(q), {
        credentials: 'same-origin'
      });
      if (!res.ok) return;
      const center = await res.json();
      const list = Array.isArray(center.myVouchers) ? center.myVouchers : [];
      if (myVouchersCount) myVouchersCount.textContent = String(list.length);
      if (myVouchersEmpty) myVouchersEmpty.classList.toggle('d-none', list.length > 0);
      while (myVouchersContainer.firstChild) myVouchersContainer.removeChild(myVouchersContainer.firstChild);
      list.forEach(card => myVouchersContainer.appendChild(renderMyVoucherCard(card)));
    } catch (_) {
      // Bỏ qua nếu không thể tải lại ngay, reload trang sẽ đồng bộ hoàn toàn từ máy chủ
    }
  }

  function markButtonClaimed(btn) {
    btn.disabled = true;
    btn.classList.remove('btn-primary');
    btn.classList.add('btn-success');
    btn.textContent = 'Đã nhận';
    const cardEl = btn.closest('.voucher-item-card');
    if (cardEl) {
      const srcBadge = cardEl.querySelector('[data-voucher-source-badge]');
      if (srcBadge) {
        srcBadge.textContent = 'Đã sở hữu';
        srcBadge.className = 'badge bg-primary text-white';
      }
    }
  }

  async function handleClaim(btn) {
    const voucherId = btn.getAttribute('data-claim-voucher-id');
    if (!voucherId || btn.disabled) return;

    const originalText = btn.textContent;
    btn.disabled = true;
    btn.textContent = 'Đang nhận mã...';

    try {
      const headers = {};
      if (csrfToken) headers[csrfHeader] = csrfToken;

      const res = await fetch('/vouchers/' + encodeURIComponent(voucherId) + '/claim', {
        method: 'POST',
        credentials: 'same-origin',
        headers
      });
      const data = await res.json().catch(() => ({}));

      if (res.status === 401) {
        showFeedback('warning', data.message || 'Vui lòng đăng nhập để nhận voucher.');
        window.location.href = '/login';
        return;
      }

      if (res.ok && data.claimed) {
        markButtonClaimed(btn);
        showFeedback('success', data.message || 'Đã nhận voucher vào ví của bạn.');
        await refreshMyVouchers();
        return;
      }

      btn.disabled = false;
      btn.textContent = originalText;
      showFeedback('danger', data.message || 'Không thể nhận voucher lúc này.');
    } catch (_) {
      btn.disabled = false;
      btn.textContent = originalText;
      showFeedback('danger', 'Lỗi kết nối khi nhận voucher. Vui lòng thử lại.');
    }
  }

  function bindCopyButton(btn) {
    btn.addEventListener('click', async () => {
      const code = btn.getAttribute('data-copy-code');
      if (!code) return;
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(code);
        }
        const prev = btn.textContent;
        btn.textContent = 'Đã sao chép';
        setTimeout(() => { btn.textContent = prev; }, 1600);
      } catch (_) {
        showFeedback('info', 'Mã voucher: ' + code);
      }
    });
  }

  document.querySelectorAll('[data-claim-voucher-id]').forEach(btn => {
    btn.addEventListener('click', () => handleClaim(btn));
  });

  document.querySelectorAll('[data-copy-code]').forEach(bindCopyButton);
})();
