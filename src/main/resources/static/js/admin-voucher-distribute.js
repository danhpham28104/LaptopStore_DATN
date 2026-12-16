/**
 * Giao diện quản trị phát voucher vào ví tài khoản khách hàng (/admin/vouchers).
 * Sử dụng textContent để tránh XSS và luôn gửi kèm CSRF header cho mọi yêu cầu POST.
 */
(function () {
  const modalEl = document.getElementById('distributeModal');
  if (!modalEl) return;

  const csrfToken = document.querySelector('meta[name="_csrf"]')?.getAttribute('content') || '';
  const csrfHeader = document.querySelector('meta[name="_csrf_header"]')?.getAttribute('content') || 'X-CSRF-TOKEN';

  const els = {
    titleCode: document.getElementById('distVoucherCodeTitle'),
    visBadge: document.getElementById('distVisibilityBadge'),
    statusBadge: document.getElementById('distStatusBadge'),
    metaGrid: document.getElementById('distVoucherMeta'),
    noteBox: document.getElementById('distVoucherNote'),
    segmentFilter: document.getElementById('distSegmentFilter'),
    selectAllFilteredBtn: document.getElementById('distSelectAllFilteredBtn'),
    searchInput: document.getElementById('distUserSearchInput'),
    searchBtn: document.getElementById('distUserSearchBtn'),
    searchResults: document.getElementById('distUserSearchResults'),
    selectedWrap: document.getElementById('distSelectedWrap'),
    selectedCount: document.getElementById('distSelectedCount'),
    previewBtn: document.getElementById('distPreviewBtn'),
    confirmBox: document.getElementById('distConfirmBox'),
    confirmDetails: document.getElementById('distConfirmDetails'),
    confirmList: document.getElementById('distConfirmRecipientList'),
    confirmSubmitBtn: document.getElementById('distConfirmSubmitBtn'),
    confirmCancelBtn: document.getElementById('distConfirmCancelBtn'),
    resultBox: document.getElementById('distResultBox'),
    holdersCount: document.getElementById('distHoldersCount'),
    holdersBody: document.getElementById('distHoldersBody'),
    assignSection: document.getElementById('distAssignSection')
  };

  let currentVoucherId = null;
  let currentVoucherMeta = null;
  let currentHolderIds = new Set();
  const selectedUsers = new Map(); // userId -> RecipientSummary
  let lastSearchResults = [];
  let segmentsLoaded = false;
  let searchTimer = null;

  function clearEl(el) {
    while (el && el.firstChild) el.removeChild(el.firstChild);
  }

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function showAlert(container, variant, lines) {
    clearEl(container);
    container.className = 'alert alert-' + variant + ' small py-2 px-3 mb-3';
    lines.forEach((line, idx) => {
      const p = el('div', idx === 0 ? 'fw-semibold' : 'mt-1', line);
      container.appendChild(p);
    });
    container.classList.remove('d-none');
  }

  function hideAlert(container) {
    if (!container) return;
    clearEl(container);
    container.classList.add('d-none');
  }

  function renderMeta(meta) {
    els.titleCode.textContent = meta.code || '';
    els.visBadge.textContent = meta.visibilityLabel || '';
    els.visBadge.className = 'badge ' + (
      meta.visibility === 'PRIVATE' ? 'bg-dark text-white' :
      meta.visibility === 'CLAIM_REQUIRED' ? 'bg-warning text-dark' :
      'bg-info-subtle text-info-emphasis border border-info-subtle'
    );

    els.statusBadge.textContent = meta.statusLabel || '';
    els.statusBadge.className = 'badge ' + (meta.statusCode === 'USABLE' ? 'bg-success' : 'bg-secondary');

    clearEl(els.metaGrid);
    const items = [
      ['Mức giảm', meta.discountLabel],
      ['Giảm tối đa', meta.maxDiscountText],
      ['Đơn tối thiểu', meta.minOrderText],
      ['Thương hiệu', meta.brandName],
      ['Giới hạn / tài khoản', meta.usageLimitText],
      ['Thời hạn', meta.validityText],
      ['Lượt còn lại', String(meta.quantity)]
    ];
    items.forEach(([label, val]) => {
      const col = el('div', 'col-6 col-md-4');
      const box = el('div', 'border rounded-2 p-2 bg-light h-100');
      box.appendChild(el('div', 'text-muted', label));
      box.appendChild(el('div', 'fw-semibold text-dark', val || '—'));
      col.appendChild(box);
      els.metaGrid.appendChild(col);
    });

    els.noteBox.textContent = meta.distributableNote || '';
    els.noteBox.className = 'alert small py-2 px-3 mb-3 ' + (meta.distributable ? 'alert-info' : 'alert-warning');
    els.assignSection.classList.toggle('d-none', !meta.distributable);
  }

  function renderHolders(recipients) {
    currentHolderIds = new Set((recipients || []).map(r => r.userId));
    els.holdersCount.textContent = String(recipients ? recipients.length : 0);

    const rowCountBadge = document.getElementById('recipientCount_' + currentVoucherId);
    if (rowCountBadge) {
      rowCountBadge.textContent = String(recipients ? recipients.length : 0);
    }

    clearEl(els.holdersBody);
    if (!recipients || recipients.length === 0) {
      const tr = el('tr');
      const td = el('td', 'text-center text-muted py-3', 'Chưa có tài khoản nào sở hữu voucher này trong ví.');
      td.colSpan = 4;
      tr.appendChild(td);
      els.holdersBody.appendChild(tr);
      return;
    }

    recipients.forEach(r => {
      const tr = el('tr');
      const tdName = el('td');
      tdName.appendChild(el('div', 'fw-semibold', r.fullName || r.username));
      tdName.appendChild(el('div', 'small text-muted', '@' + (r.username || '')));
      tr.appendChild(tdName);
      tr.appendChild(el('td', 'small', r.email || '—'));
      tr.appendChild(el('td', 'small', r.phone || '—'));
      tr.appendChild(el('td', 'small text-nowrap', r.assignedAt || '—'));
      els.holdersBody.appendChild(tr);
    });
  }

  function renderSelected() {
    els.selectedCount.textContent = String(selectedUsers.size);
    clearEl(els.selectedWrap);
    if (selectedUsers.size === 0) {
      els.selectedWrap.appendChild(el('span', 'text-muted small', 'Chưa chọn tài khoản nào.'));
      els.previewBtn.disabled = true;
      els.confirmBox.classList.add('d-none');
      return;
    }
    els.previewBtn.disabled = false;
    selectedUsers.forEach((u, uid) => {
      const chip = el('span', 'badge bg-primary-subtle text-primary-emphasis border border-primary-subtle d-inline-flex align-items-center gap-1 py-2 px-2');
      const label = (u.fullName || u.username) + ' (@' + u.username + ')';
      chip.appendChild(el('span', '', label));
      const removeBtn = el('button', 'btn-close btn-close-sm ms-1');
      removeBtn.type = 'button';
      removeBtn.style.fontSize = '0.55rem';
      removeBtn.setAttribute('aria-label', 'Bỏ chọn ' + label);
      removeBtn.addEventListener('click', () => {
        selectedUsers.delete(uid);
        renderSelected();
        syncCheckboxes();
      });
      chip.appendChild(removeBtn);
      els.selectedWrap.appendChild(chip);
    });
  }

  function syncCheckboxes() {
    els.searchResults.querySelectorAll('input[type="checkbox"][data-uid]').forEach(cb => {
      const uid = Number(cb.dataset.uid);
      cb.checked = selectedUsers.has(uid);
    });
  }

  function updateSelectAllBtn() {
    if (!els.selectAllFilteredBtn) return;
    const eligibleCount = lastSearchResults.filter(u => !currentHolderIds.has(u.userId)).length;
    els.selectAllFilteredBtn.disabled = eligibleCount === 0;
  }

  function renderSearchResults(users) {
    lastSearchResults = Array.isArray(users) ? users : [];
    updateSelectAllBtn();
    clearEl(els.searchResults);
    if (lastSearchResults.length === 0) {
      els.searchResults.appendChild(el('div', 'list-group-item text-muted small text-center py-3', 'Không tìm thấy tài khoản phù hợp.'));
      return;
    }
    lastSearchResults.forEach(u => {
      const item = el('label', 'list-group-item list-group-item-action d-flex align-items-center justify-content-between gap-2 py-2');
      item.style.cursor = 'pointer';

      const left = el('div', 'd-flex align-items-center gap-2 min-w-0');
      const cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.className = 'form-check-input mt-0 flex-shrink-0';
      cb.dataset.uid = String(u.userId);
      cb.checked = selectedUsers.has(u.userId);
      cb.addEventListener('change', () => {
        if (cb.checked) {
          selectedUsers.set(u.userId, u);
        } else {
          selectedUsers.delete(u.userId);
        }
        renderSelected();
      });

      const info = el('div', 'min-w-0');
      info.appendChild(el('div', 'fw-semibold small text-truncate', (u.fullName || u.username) + ' (@' + u.username + ')'));
      const sub = [u.email, u.phone].filter(Boolean).join(' · ');
      info.appendChild(el('div', 'text-muted', sub || 'ID #' + u.userId));
      info.lastChild.style.fontSize = '0.78rem';

      left.appendChild(cb);
      left.appendChild(info);
      item.appendChild(left);

      const badges = el('div', 'd-flex flex-column align-items-end gap-1 flex-shrink-0');
      if (u.rfmSegment) {
        const segBadge = el('span', 'badge bg-light text-secondary border', u.rfmSegment);
        segBadge.style.fontSize = '0.68rem';
        badges.appendChild(segBadge);
      }
      if (currentHolderIds.has(u.userId)) {
        badges.appendChild(el('span', 'badge bg-success-subtle text-success-emphasis border border-success-subtle', 'Đã có trong ví'));
      }
      if (badges.childNodes.length > 0) {
        item.appendChild(badges);
      }
      els.searchResults.appendChild(item);
    });
  }

  async function loadRfmSegments() {
    if (!els.segmentFilter || segmentsLoaded) return;
    try {
      const res = await fetch('/admin/api/vouchers/rfm-segments', { credentials: 'same-origin' });
      if (!res.ok) return;
      const segments = await res.json();
      clearEl(els.segmentFilter);
      els.segmentFilter.appendChild(el('option', '', '-- Tất cả phân khúc RFM --'));
      els.segmentFilter.firstChild.value = '';
      (segments || []).forEach(s => {
        const opt = document.createElement('option');
        opt.value = s.segmentName || '';
        opt.textContent = (s.segmentName || '') + ' (' + (s.customerCount ?? 0) + ')';
        els.segmentFilter.appendChild(opt);
      });
      segmentsLoaded = true;
    } catch (e) {
      // Bỏ qua nếu không tải được danh sách phân khúc
    }
  }

  async function searchUsers(keyword) {
    try {
      const segment = els.segmentFilter ? (els.segmentFilter.value || '') : '';
      const limit = segment ? 200 : 20;
      const url = '/admin/api/vouchers/recipients?limit=' + limit +
        '&q=' + encodeURIComponent(keyword || '') +
        '&segment=' + encodeURIComponent(segment);
      const res = await fetch(url, {
        credentials: 'same-origin'
      });
      if (!res.ok) {
        lastSearchResults = [];
        updateSelectAllBtn();
        clearEl(els.searchResults);
        els.searchResults.appendChild(el('div', 'list-group-item text-danger small', 'Không thể tải danh sách tài khoản (HTTP ' + res.status + ').'));
        return;
      }
      const data = await res.json();
      renderSearchResults(data);
    } catch (e) {
      lastSearchResults = [];
      updateSelectAllBtn();
      clearEl(els.searchResults);
      els.searchResults.appendChild(el('div', 'list-group-item text-danger small', 'Lỗi kết nối khi tìm kiếm tài khoản.'));
    }
  }

  async function loadVoucherDetail(voucherId) {
    currentVoucherId = voucherId;
    currentVoucherMeta = null;
    selectedUsers.clear();
    renderSelected();
    hideAlert(els.resultBox);
    els.confirmBox.classList.add('d-none');
    els.searchInput.value = '';
    if (els.segmentFilter) els.segmentFilter.value = '';

    clearEl(els.holdersBody);
    const loadingTr = el('tr');
    const loadingTd = el('td', 'text-center text-muted py-3', 'Đang tải thông tin voucher...');
    loadingTd.colSpan = 4;
    loadingTr.appendChild(loadingTd);
    els.holdersBody.appendChild(loadingTr);

    try {
      const res = await fetch('/admin/api/vouchers/' + encodeURIComponent(voucherId) + '/recipients', {
        credentials: 'same-origin'
      });
      const data = await res.json();
      if (!res.ok) {
        showAlert(els.resultBox, 'danger', [data.message || 'Không thể tải thông tin voucher.']);
        return;
      }
      currentVoucherMeta = data.voucher;
      renderMeta(data.voucher);
      renderHolders(data.recipients || []);
      if (data.voucher.distributable) {
        await Promise.all([loadRfmSegments(), searchUsers('')]);
      }
    } catch (e) {
      showAlert(els.resultBox, 'danger', ['Lỗi kết nối khi tải danh sách người sở hữu voucher.']);
    }
  }

  function showConfirmPreview() {
    if (!currentVoucherMeta || selectedUsers.size === 0) return;
    hideAlert(els.resultBox);

    els.confirmDetails.textContent =
      'Mã ' + currentVoucherMeta.code + ' (' + currentVoucherMeta.discountLabel +
      ', đơn tối thiểu ' + currentVoucherMeta.minOrderText +
      ', giảm tối đa ' + currentVoucherMeta.maxDiscountText +
      ', thời hạn ' + currentVoucherMeta.validityText + '). ' +
      'Thao tác này chỉ thêm mã vào ví khách hàng, không trừ lượt sử dụng còn lại.';

    clearEl(els.confirmList);
    selectedUsers.forEach(u => {
      const li = el('li', 'small',
        (u.fullName || u.username) + ' (@' + u.username + ' – ' + (u.email || '') + ')' +
        (currentHolderIds.has(u.userId) ? ' [đã sở hữu]' : '')
      );
      els.confirmList.appendChild(li);
    });
    els.confirmBox.classList.remove('d-none');
    els.confirmBox.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  }

  async function submitDistribution() {
    if (!currentVoucherId || selectedUsers.size === 0) return;
    const userIds = Array.from(selectedUsers.keys());
    els.confirmSubmitBtn.disabled = true;
    els.confirmSubmitBtn.textContent = 'Đang phát voucher...';

    try {
      const headers = { 'Content-Type': 'application/json' };
      if (csrfToken) headers[csrfHeader] = csrfToken;

      const res = await fetch('/admin/api/vouchers/' + encodeURIComponent(currentVoucherId) + '/distribute', {
        method: 'POST',
        credentials: 'same-origin',
        headers,
        body: JSON.stringify({ userIds })
      });
      const data = await res.json();
      if (!res.ok || !data.ok) {
        showAlert(els.resultBox, 'danger', [data.message || 'Không thể phát voucher.']);
        return;
      }

      const lines = [
        data.message || 'Đã hoàn tất phát voucher.',
        'Phát mới: ' + data.newlyAssignedCount + ' · Đã sở hữu trước đó: ' + data.alreadyOwnedCount + ' · Thất bại: ' + data.failedCount
      ];
      if (Array.isArray(data.failed) && data.failed.length > 0) {
        data.failed.forEach(f => lines.push('Tài khoản #' + f.userId + ': ' + f.reason));
      }
      showAlert(els.resultBox, data.failedCount > 0 ? 'warning' : 'success', lines);

      renderHolders(data.recipients || []);
      selectedUsers.clear();
      renderSelected();
      els.confirmBox.classList.add('d-none');
      await searchUsers(els.searchInput.value);
    } catch (e) {
      showAlert(els.resultBox, 'danger', ['Lỗi kết nối khi thực hiện phát voucher.']);
    } finally {
      els.confirmSubmitBtn.disabled = false;
      els.confirmSubmitBtn.textContent = 'Xác nhận phát voucher';
    }
  }

  document.querySelectorAll('[data-distribute-voucher-id]').forEach(btn => {
    btn.addEventListener('click', () => {
      const vid = btn.getAttribute('data-distribute-voucher-id');
      if (vid) loadVoucherDetail(vid);
    });
  });

  els.segmentFilter?.addEventListener('change', () => searchUsers(els.searchInput.value));
  els.selectAllFilteredBtn?.addEventListener('click', () => {
    lastSearchResults.forEach(u => {
      if (!currentHolderIds.has(u.userId)) {
        selectedUsers.set(u.userId, u);
      }
    });
    renderSelected();
    syncCheckboxes();
  });

  els.searchBtn?.addEventListener('click', () => searchUsers(els.searchInput.value));
  els.searchInput?.addEventListener('input', () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => searchUsers(els.searchInput.value), 250);
  });
  els.searchInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      searchUsers(els.searchInput.value);
    }
  });

  els.previewBtn?.addEventListener('click', showConfirmPreview);
  els.confirmCancelBtn?.addEventListener('click', () => els.confirmBox.classList.add('d-none'));
  els.confirmSubmitBtn?.addEventListener('click', submitDistribution);
})();
