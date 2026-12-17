(function () {
    'use strict';

    const API_BASE = '/admin/api/reconciliation';
    const vndFormatter = new Intl.NumberFormat('vi-VN');

    const PAYMENT_METHOD_LABELS = {
        SEPAY: 'Chuyển khoản SePay',
        COD: 'Thanh toán khi nhận hàng (COD)'
    };

    const PAYMENT_STATUS_LABELS = {
        PENDING: 'Chờ thanh toán',
        PAID: 'Đã thanh toán',
        FAILED: 'Thất bại / Đã hủy',
        REFUND_PENDING: 'Chờ hoàn tiền',
        REFUNDED: 'Đã hoàn tiền'
    };

    const ORDER_STATUS_LABELS = {
        CHO_THANH_TOAN: 'Chờ thanh toán',
        CHO_XAC_NHAN: 'Chờ xác nhận',
        DA_XAC_NHAN: 'Đã xác nhận',
        DANG_CHUAN_BI: 'Chuẩn bị hàng',
        DANG_GIAO: 'Đang giao',
        HOAN_THANH: 'Hoàn thành',
        DA_HUY: 'Đã hủy',
        YEU_CAU_HOAN_TRA: 'Yêu cầu hoàn trả',
        DA_HOAN_TRA: 'Đã hoàn trả',
        DA_HOAN_TIEN: 'Đã hoàn tiền'
    };

    const TX_SOURCE_LABELS = {
        SEPAY: 'Chuyển khoản SePay',
        DEMO: 'Thanh toán trực tuyến'
    };

    const TX_OUTCOME_LABELS = {
        PAID: 'Đủ tiền',
        UNDERPAID: 'Nhận thiếu',
        OVERPAID: 'Nhận thừa',
        EXTRA_AFTER_PAID: 'Nhận thêm sau khi đã thanh toán',
        LATE_AFTER_CANCEL: 'Tiền vào sau khi đã hủy',
        WRONG_STATE: 'Tiền vào sai trạng thái đơn',
        OUT_OF_STOCK: 'Đủ tiền nhưng hết hàng',
        UNMATCHED: 'Chưa khớp đơn'
    };

    const state = {
        reconState: '',
        q: '',
        ordersPage: 0,
        completedQ: '',
        completedMethod: '',
        completedFromDate: '',
        completedToDate: '',
        completedPage: 0,
        unmatchedPage: 0,
        size: 20
    };

    const csrfToken = document.querySelector('meta[name="_csrf"]')?.content || '';
    const detailModalEl = document.getElementById('reconciliationDetailModal');
    const detailModal = new bootstrap.Modal(detailModalEl);

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = String(text);
        return node;
    }

    function formatMoney(val) {
        if (val === null || val === undefined || val === '') return '0 ₫';
        const n = Number(val);
        if (Number.isNaN(n)) return String(val);
        return vndFormatter.format(Math.round(n)) + ' ₫';
    }

    function formatActionNoteLabel(text) {
        if (!text) return '';
        return String(text).replace(/(\d+(?:\.\d+)?)\s*₫/g, (_, num) => formatMoney(num));
    }

    function formatDateTime(iso) {
        if (!iso) return '—';
        const s = String(iso);
        const parts = s.split('T');
        if (parts.length < 2) return s;
        const [y, m, d] = parts[0].split('-');
        const hms = parts[1].slice(0, 8);
        return `${d}/${m}/${y} ${hms}`;
    }

    function labelPaymentMethod(m) {
        return PAYMENT_METHOD_LABELS[m] || m || '—';
    }

    function labelPaymentStatus(s) {
        return PAYMENT_STATUS_LABELS[s] || s || 'Chưa ghi nhận';
    }

    function labelOrderStatus(s) {
        return ORDER_STATUS_LABELS[s] || s || '—';
    }

    function showPageAlert(kind, text) {
        const box = document.getElementById('pageAlert');
        box.className = `alert alert-${kind}`;
        box.textContent = text;
        box.classList.remove('d-none');
    }

    function hidePageAlert() {
        const box = document.getElementById('pageAlert');
        box.classList.add('d-none');
        box.textContent = '';
    }

    async function apiGet(url) {
        const resp = await fetch(url, { credentials: 'same-origin' });
        const text = await resp.text();
        let data = null;
        try {
            data = text ? JSON.parse(text) : null;
        } catch (e) {
            data = null;
        }
        if (!resp.ok) {
            const err = new Error((data && data.message) || `Yêu cầu thất bại (${resp.status})`);
            err.status = resp.status;
            err.data = data;
            throw err;
        }
        return data;
    }

    // ───────────────────────── Danh sách đơn cần đối soát ─────────────────────────

    async function loadOrders() {
        hidePageAlert();
        const params = new URLSearchParams({
            page: String(state.ordersPage),
            size: String(state.size)
        });
        if (state.reconState) params.set('state', state.reconState);
        if (state.q) params.set('q', state.q);

        try {
            const data = await apiGet(`${API_BASE}?${params.toString()}`);
            renderOrders(data);
        } catch (err) {
            showPageAlert('danger', err.message || 'Không tải được danh sách đối soát.');
        }
    }

    function describeDelta(item) {
        if (Number(item.amountMissing) > 0) {
            return { text: `Thiếu ${formatMoney(item.amountMissing)}`, cls: 'text-danger fw-semibold' };
        }
        if (Number(item.amountToRefund) > 0) {
            return { text: `Cần hoàn ${formatMoney(item.amountToRefund)}`, cls: 'text-danger fw-semibold' };
        }
        if (Number(item.amountExcess) > 0) {
            return { text: `Thừa ${formatMoney(item.amountExcess)}`, cls: 'text-warning-emphasis fw-semibold' };
        }
        return { text: 'Khớp / 0 ₫', cls: 'text-muted' };
    }

    function renderOrders(pageData) {
        const tbody = document.getElementById('reconOrdersBody');
        tbody.replaceChildren();
        const items = pageData.items || [];
        document.getElementById('ordersCountBadge').textContent = String(pageData.totalItems || 0);

        if (!items.length) {
            const tr = el('tr');
            const td = el('td', 'text-center text-muted py-4');
            td.colSpan = 9;
            if (state.q) {
                td.appendChild(el('div', 'mb-2', `Không tìm thấy đơn "${state.q}" trong danh sách Cần xử lý.`));
                const lookupBtn = el('button', 'btn btn-sm btn-outline-dark', `Tra cứu mọi đơn với mã "${state.q}"`);
                lookupBtn.type = 'button';
                lookupBtn.addEventListener('click', () => lookupOrder(state.q));
                td.appendChild(lookupBtn);
            } else {
                td.textContent = 'Không có đơn nào trong danh sách cần đối soát theo bộ lọc hiện tại. Dùng nút "Tra cứu mọi đơn" nếu muốn xem đơn chưa nhận tiền hoặc đã thanh toán đủ.';
            }
            tr.appendChild(td);
            tbody.appendChild(tr);
        } else {
            items.forEach(item => tbody.appendChild(buildOrderRow(item)));
        }

        document.getElementById('ordersSummary').textContent =
            `Tổng ${pageData.totalItems || 0} đơn · Trang ${(pageData.page || 0) + 1}/${Math.max(1, pageData.totalPages || 1)}`;
        renderPagination('ordersPagination', pageData.page || 0, pageData.totalPages || 0, p => {
            state.ordersPage = p;
            loadOrders();
        });
    }

    function buildOrderRow(item) {
        const tr = el('tr');

        const tdCode = el('td');
        tdCode.appendChild(el('div', 'fw-bold text-dark', item.orderCode || `#${item.orderId}`));
        tdCode.appendChild(el('div', 'small text-muted', `ID #${item.orderId}`));
        tr.appendChild(tdCode);

        const tdOrderStatus = el('td');
        tdOrderStatus.appendChild(el('span', 'badge bg-light text-dark border', item.orderStatusLabel || labelOrderStatus(item.orderStatus)));
        tr.appendChild(tdOrderStatus);

        const tdMethod = el('td', 'small');
        tdMethod.appendChild(el('div', 'fw-semibold', labelPaymentMethod(item.paymentMethod)));
        tdMethod.appendChild(el('div', 'text-muted', labelPaymentStatus(item.paymentStatus)));
        tr.appendChild(tdMethod);

        tr.appendChild(el('td', 'text-end fw-semibold text-nowrap', formatMoney(item.amountDue)));
        const tdGot = el('td', 'text-end text-nowrap');
        tdGot.appendChild(el('div', item.unverifiedCollection ? 'text-warning-emphasis fw-semibold' : 'text-success fw-semibold', formatMoney(item.amountReceived)));
        if (item.unverifiedCollection) {
            tdGot.appendChild(el('div', 'small text-warning-emphasis', 'Chưa xác minh tiền đã thu'));
        }
        tr.appendChild(tdGot);

        const delta = describeDelta(item);
        tr.appendChild(el('td', `text-end text-nowrap ${delta.cls}`, delta.text));

        const tdRecon = el('td');
        tdRecon.appendChild(el('span', `badge recon-state-${item.state}`, item.stateLabel || item.state));
        if (item.reason) {
            tdRecon.appendChild(el('div', 'small text-muted mt-1', item.reason));
        }
        tr.appendChild(tdRecon);

        const tdHold = el('td', 'small');
        tdHold.appendChild(el('div', '', item.inventoryHeld ? 'Đang giữ/trừ kho' : 'Không giữ kho'));
        if (item.holdUntil) {
            tdHold.appendChild(el('div', 'text-danger', `Hạn giữ: ${formatDateTime(item.holdUntil)}`));
        }
        if (item.lastReceivedAt) {
            tdHold.appendChild(el('div', 'text-muted', `Nhận lúc: ${formatDateTime(item.lastReceivedAt)}`));
        }
        tr.appendChild(tdHold);

        const tdAct = el('td');
        const wrap = el('div', 'd-flex flex-wrap gap-1');
        const btnDetail = el('button', 'btn btn-sm btn-primary text-nowrap', 'Xem đối soát');
        btnDetail.type = 'button';
        btnDetail.addEventListener('click', () => openOrderDetail(item.orderId));

        const linkAdmin = el('a', 'btn btn-sm btn-outline-secondary text-nowrap', 'Đơn Admin');
        linkAdmin.href = `/admin/orders/${item.orderId}`;

        wrap.append(btnDetail, linkAdmin);
        tdAct.appendChild(wrap);
        tr.appendChild(tdAct);

        return tr;
    }

    // ───────────────────────── Giao dịch chưa khớp đơn (UNMATCHED) ─────────────────────────

    async function loadCompleted() {
        const params = new URLSearchParams({ page: state.completedPage, size: state.size });
        if (state.completedQ) params.set('q', state.completedQ);
        if (state.completedMethod) params.set('method', state.completedMethod);
        if (state.completedFromDate) params.set('fromDate', state.completedFromDate);
        if (state.completedToDate) params.set('toDate', state.completedToDate);

        const tbody = document.getElementById('reconCompletedBody');
        tbody.replaceChildren();
        const loadingTr = el('tr');
        const loadingTd = el('td', 'text-center text-muted py-4', 'Đang tải danh sách đơn đã hoàn thành...');
        loadingTd.colSpan = 8;
        loadingTr.appendChild(loadingTd);
        tbody.appendChild(loadingTr);

        try {
            const res = await fetch(`${API_BASE}/completed?${params.toString()}`, { headers: { Accept: 'application/json' } });
            if (!res.ok) throw new Error('HTTP ' + res.status);
            renderCompleted(await res.json());
        } catch (err) {
            tbody.replaceChildren();
            const tr = el('tr');
            const td = el('td', 'text-center text-danger py-4', 'Không tải được danh sách đơn đã hoàn thành.');
            td.colSpan = 8;
            tr.appendChild(td);
            tbody.appendChild(tr);
        }
    }

    function renderCompleted(pageData) {
        const tbody = document.getElementById('reconCompletedBody');
        tbody.replaceChildren();
        const items = pageData.items || [];
        document.getElementById('completedCountBadge').textContent = String(pageData.totalItems || 0);

        if (!items.length) {
            const tr = el('tr');
            const td = el('td', 'text-center text-muted py-4', 'Không có đơn đã hoàn thành nào khớp bộ lọc hiện tại.');
            td.colSpan = 8;
            tr.appendChild(td);
            tbody.appendChild(tr);
        } else {
            items.forEach(item => {
                const tr = el('tr');
                const tdCode = el('td');
                tdCode.appendChild(el('div', 'fw-bold text-dark', item.orderCode || `#${item.orderId}`));
                tdCode.appendChild(el('div', 'small text-muted', `ID #${item.orderId}`));
                tr.appendChild(tdCode);

                const tdStatus = el('td');
                tdStatus.appendChild(el('span', 'badge bg-success-subtle text-success-emphasis border border-success-subtle', item.orderStatusLabel || labelOrderStatus(item.orderStatus)));
                tr.appendChild(tdStatus);

                const tdMethod = el('td', 'small');
                tdMethod.appendChild(el('div', 'fw-semibold', labelPaymentMethod(item.paymentMethod)));
                tdMethod.appendChild(el('div', 'text-muted', labelPaymentStatus(item.paymentStatus)));
                tr.appendChild(tdMethod);

                tr.appendChild(el('td', 'text-end fw-semibold text-nowrap', formatMoney(item.amountDue)));
                const isCodPaid = item.paymentMethod === 'COD' && Number(item.amountReceived || 0) === 0;
                tr.appendChild(el('td', 'text-end text-success fw-semibold text-nowrap',
                    isCodPaid ? `${formatMoney(item.amountDue)} (Thu COD)` : formatMoney(item.amountReceived)));

                const tdRecon = el('td');
                tdRecon.appendChild(el('span', `badge recon-state-${item.state}`, item.stateLabel || item.state));
                tr.appendChild(tdRecon);

                tr.appendChild(el('td', 'small text-muted text-nowrap', formatDateTime(item.completedAt)));

                const tdAct = el('td');
                const wrap = el('div', 'd-flex flex-wrap gap-1');
                const btnDetail = el('button', 'btn btn-sm btn-primary text-nowrap', 'Xem đối soát');
                btnDetail.type = 'button';
                btnDetail.addEventListener('click', () => openOrderDetail(item.orderId));
                const linkAdmin = el('a', 'btn btn-sm btn-outline-secondary text-nowrap', 'Đơn Admin');
                linkAdmin.href = `/admin/orders/${item.orderId}`;
                wrap.append(btnDetail, linkAdmin);
                tdAct.appendChild(wrap);
                tr.appendChild(tdAct);

                tbody.appendChild(tr);
            });
        }

        document.getElementById('completedSummary').textContent =
            `Tổng ${pageData.totalItems || 0} đơn · Trang ${(pageData.page || 0) + 1}/${Math.max(1, pageData.totalPages || 1)}`;
        renderPagination('completedPagination', pageData.page || 0, pageData.totalPages || 0, p => {
            state.completedPage = p;
            loadCompleted();
        });
    }

    async function loadUnmatched() {
        const params = new URLSearchParams({
            page: String(state.unmatchedPage),
            size: String(state.size)
        });
        try {
            const data = await apiGet(`${API_BASE}/unmatched?${params.toString()}`);
            renderUnmatched(data);
        } catch (err) {
            showPageAlert('danger', err.message || 'Không tải được giao dịch chưa khớp.');
        }
    }

    function renderUnmatched(pageData) {
        const tbody = document.getElementById('reconUnmatchedBody');
        tbody.replaceChildren();
        const items = pageData.items || [];
        document.getElementById('unmatchedCountBadge').textContent = String(pageData.totalItems || 0);

        if (!items.length) {
            const tr = el('tr');
            const td = el('td', 'text-center text-muted py-4', 'Không có giao dịch chưa khớp đơn nào.');
            td.colSpan = 6;
            tr.appendChild(td);
            tbody.appendChild(tr);
        } else {
            items.forEach(tx => {
                const tr = el('tr');
                tr.appendChild(el('td', 'text-nowrap small', formatDateTime(tx.receivedAt)));
                const tdId = el('td');
                tdId.appendChild(el('code', '', tx.transactionId));
                tr.appendChild(tdId);
                tr.appendChild(el('td', 'fw-semibold', tx.orderCodeReceived || '—'));
                const tdSrc = el('td');
                tdSrc.appendChild(el('span', 'badge bg-light text-dark border', TX_SOURCE_LABELS[tx.source] || tx.source));
                tr.appendChild(tdSrc);
                tr.appendChild(el('td', 'text-end fw-semibold text-danger text-nowrap', formatMoney(tx.amount)));
                const tdOut = el('td');
                tdOut.appendChild(el('span', 'badge bg-secondary-subtle text-dark border', TX_OUTCOME_LABELS[tx.outcome] || tx.outcome));
                tr.appendChild(tdOut);
                tbody.appendChild(tr);
            });
        }

        document.getElementById('unmatchedSummary').textContent =
            `Tổng ${pageData.totalItems || 0} giao dịch chưa khớp · Trang ${(pageData.page || 0) + 1}/${Math.max(1, pageData.totalPages || 1)}`;
        renderPagination('unmatchedPagination', pageData.page || 0, pageData.totalPages || 0, p => {
            state.unmatchedPage = p;
            loadUnmatched();
        });
    }

    function renderPagination(ulId, current, total, onPick) {
        const ul = document.getElementById(ulId);
        ul.replaceChildren();
        if (total <= 1) return;

        const addBtn = (label, idx, disabled, active) => {
            const li = el('li', `page-item${disabled ? ' disabled' : ''}${active ? ' active' : ''}`);
            const btn = el('button', 'page-link', label);
            btn.type = 'button';
            if (!disabled && !active) {
                btn.addEventListener('click', () => onPick(idx));
            }
            li.appendChild(btn);
            ul.appendChild(li);
        };

        addBtn('Trước', current - 1, current <= 0, false);
        for (let i = 0; i < total; i++) {
            addBtn(String(i + 1), i, false, i === current);
        }
        addBtn('Sau', current + 1, current >= total - 1, false);
    }

    // ───────────────────────── Hồ sơ chi tiết đối soát & Xác nhận thao tác ─────────────────────────

    async function openOrderDetail(orderId) {
        document.getElementById('detailModalTitle').textContent = `Hồ sơ đối soát đơn #${orderId}`;
        document.getElementById('detailAdminOrderLink').href = `/admin/orders/${orderId}`;
        const body = document.getElementById('detailModalBody');
        body.textContent = 'Đang tải hồ sơ đối soát...';
        detailModal.show();

        try {
            const v = await apiGet(`${API_BASE}/orders/${orderId}`);
            renderDetailModal(v);
        } catch (err) {
            body.replaceChildren(el('div', 'alert alert-danger mb-0', err.message || 'Không tải được hồ sơ đối soát.'));
        }
    }

    async function lookupOrder(query) {
        hidePageAlert();
        const trimmed = (query || '').trim();
        if (!trimmed) {
            showPageAlert('warning', 'Vui lòng nhập mã đơn hàng (VD: DH20261213-...) hoặc ID đơn để tra cứu.');
            return;
        }
        try {
            const v = await apiGet(`${API_BASE}/lookup?q=${encodeURIComponent(trimmed)}`);
            renderDetailModal(v);
            document.getElementById('detailAdminOrderLink').href = `/admin/orders/${v.orderId}`;
            detailModal.show();
        } catch (err) {
            showPageAlert('warning', err.message || 'Không tìm thấy đơn hàng.');
        }
    }

    function renderDetailModal(v) {
        document.getElementById('detailModalTitle').textContent =
            `Hồ sơ đối soát ${v.orderCode || '#' + v.orderId}`;
        document.getElementById('detailAdminOrderLink').href = `/admin/orders/${v.orderId}`;

        const body = document.getElementById('detailModalBody');
        const root = el('div', 'd-flex flex-column gap-3');

        // 1. Header summary
        const headerCard = el('div', 'border rounded p-3 bg-light');
        const badges = el('div', 'd-flex flex-wrap align-items-center gap-2 mb-2');
        badges.appendChild(el('span', 'fw-bold fs-6', v.orderCode || `#${v.orderId}`));
        badges.appendChild(el('span', 'badge bg-white text-dark border', v.orderStatusLabel || labelOrderStatus(v.orderStatus)));
        badges.appendChild(el('span', `badge recon-state-${v.state}`, v.stateLabel || v.state));
        badges.appendChild(el('span', 'badge bg-white text-dark border', labelPaymentMethod(v.paymentMethod)));
        badges.appendChild(el('span', 'badge bg-secondary-subtle text-dark border', labelPaymentStatus(v.paymentStatus)));
        headerCard.appendChild(badges);

        if (v.reason) {
            headerCard.appendChild(el('div', 'small fw-semibold text-dark', `Lý do: ${v.reason}`));
        }
        if (v.refundBasis) {
            const basisClass = v.unverifiedCollection ? 'alert alert-warning py-2 px-3 small mt-2 mb-0' : 'small text-muted mt-1';
            headerCard.appendChild(el('div', basisClass, `Căn cứ số tiền hoàn: ${v.refundBasis}`));
        }
        const holdLine = el('div', 'small text-muted mt-1');
        holdLine.textContent = `Tồn kho: ${v.inventoryHeld ? 'Đang giữ / đã trừ cho đơn' : 'Chưa giữ / đã nhả'}`
            + (v.holdUntil ? ` · Giữ hàng tới: ${formatDateTime(v.holdUntil)}` : '')
            + (v.lastReceivedAt ? ` · Lần nhận cuối: ${formatDateTime(v.lastReceivedAt)}` : '');
        headerCard.appendChild(holdLine);

        if (v.note) {
            const noteDiv = el('div', 'small text-dark mt-2 p-2 bg-white border rounded');
            noteDiv.textContent = `Ghi chú đối soát: ${v.note}`;
            headerCard.appendChild(noteDiv);
        }
        root.appendChild(headerCard);

        // 2. Money cards
        const moneyRow = el('div', 'row g-2');
        const isCodPaidDetail = v.paymentMethod === 'COD' && v.paymentStatus === 'PAID' && Number(v.amountReceived || 0) === 0 && v.state === 'SETTLED';
        const cards = [
            { label: 'Phải trả (đã chốt trên đơn)', value: formatMoney(v.amountDue), cls: 'text-dark' },
            {
                label: v.unverifiedCollection ? 'Tổng đã nhận (chưa xác minh)' : 'Tổng đã nhận',
                value: isCodPaidDetail ? `${formatMoney(v.amountDue)} (Thu COD)` : formatMoney(v.amountReceived),
                cls: v.unverifiedCollection ? 'text-warning-emphasis' : 'text-success'
            },
            { label: 'Còn thiếu', value: formatMoney(v.amountMissing), cls: Number(v.amountMissing) > 0 ? 'text-danger' : 'text-muted' },
            { label: 'Chuyển thừa', value: formatMoney(v.amountExcess), cls: Number(v.amountExcess) > 0 ? 'text-danger' : 'text-muted' },
            { label: 'Cần hoàn lại (chưa hoàn)', value: formatMoney(v.amountToRefund), cls: Number(v.amountToRefund) > 0 ? 'text-danger' : 'text-muted' }
        ];
        cards.forEach(c => {
            const col = el('div', 'col-6 col-md');
            const box = el('div', 'recon-money-card');
            box.appendChild(el('div', 'small text-muted mb-1', c.label));
            box.appendChild(el('div', `fw-bold fs-6 ${c.cls}`, c.value));
            col.appendChild(box);
            moneyRow.appendChild(col);
        });
        root.appendChild(moneyRow);

        // 3. Allowed actions + inline confirmation box
        const actionBox = el('div', 'border rounded p-3 bg-white');
        actionBox.appendChild(el('h6', 'fw-bold mb-2', 'Thao tác đối soát được phép'));
        const confirmHost = el('div', 'mt-3 d-none');

        const actions = v.actions || [];
        if (!actions.length) {
            actionBox.appendChild(el('div', 'small text-muted', 'Đơn hàng hiện không có thao tác đối soát bổ sung nào.'));
        } else {
            const btnRow = el('div', 'd-flex flex-wrap gap-2 align-items-center');
            const notes = [];

            actions.forEach(act => {
                if (!act.targetStatus) {
                    // Read-only guidance (WAIT_TOP_UP, REFUND_OUTSIDE)
                    notes.push(act);
                    return;
                }
                const isAccept = act.code === 'ACCEPT';
                const btn = el('button', isAccept ? 'btn btn-success btn-sm' : 'btn btn-outline-danger btn-sm', act.label);
                btn.type = 'button';
                if (!act.enabled) {
                    btn.disabled = true;
                    const wrap = el('div', 'd-inline-flex flex-column');
                    wrap.appendChild(btn);
                    if (act.blockedReason) {
                        wrap.appendChild(el('span', 'small text-danger mt-1', act.blockedReason));
                    }
                    btnRow.appendChild(wrap);
                } else {
                    btn.addEventListener('click', () => showActionConfirmPanel(confirmHost, v, act));
                    btnRow.appendChild(btn);
                }
            });

            if (btnRow.childElementCount > 0) {
                actionBox.appendChild(btnRow);
            }
            notes.forEach(n => {
                const info = el('div', 'alert alert-info py-2 px-3 small mt-2 mb-0');
                info.textContent = formatActionNoteLabel(n.label);
                actionBox.appendChild(info);
            });
        }
        actionBox.appendChild(confirmHost);
        root.appendChild(actionBox);

        // 4. Ledger transactions (payment_transaction)
        const txBox = el('div', 'border rounded p-3 bg-white');
        txBox.appendChild(el('h6', 'fw-bold mb-2', 'Lịch sử giao dịch thanh toán'));
        const txs = v.transactions || [];
        if (!txs.length) {
            txBox.appendChild(el('div', 'small text-muted', 'Chưa có giao dịch chuyển khoản nào được ghi nhận cho đơn hàng này.'));
        } else {
            const tWrap = el('div', 'table-responsive');
            const table = el('table', 'table table-sm table-bordered align-middle mb-0 small');
            const thead = el('thead', 'table-light');
            const htr = el('tr');
            ['Thời gian', 'Mã giao dịch', 'Nguồn', 'Số tiền', 'Kết quả', 'Tổng nhận sau GD'].forEach(h => htr.appendChild(el('th', '', h)));
            thead.appendChild(htr);
            table.appendChild(thead);

            const tbody = el('tbody');
            txs.forEach(tx => {
                const tr = el('tr');
                tr.appendChild(el('td', 'text-nowrap', formatDateTime(tx.receivedAt)));
                const tdId = el('td');
                tdId.appendChild(el('code', '', tx.transactionId));
                tr.appendChild(tdId);
                tr.appendChild(el('td', '', TX_SOURCE_LABELS[tx.source] || tx.source));
                tr.appendChild(el('td', 'text-end fw-semibold text-nowrap', formatMoney(tx.amount)));
                tr.appendChild(el('td', '', TX_OUTCOME_LABELS[tx.outcome] || tx.outcome));
                tr.appendChild(el('td', 'text-end text-nowrap', formatMoney(tx.receivedTotal)));
                tbody.appendChild(tr);
            });
            table.appendChild(tbody);
            tWrap.appendChild(table);
            txBox.appendChild(tWrap);
        }
        root.appendChild(txBox);

        // 5. Status history (order_status_history)
        const histBox = el('div', 'border rounded p-3 bg-white');
        histBox.appendChild(el('h6', 'fw-bold mb-2', 'Lịch sử trạng thái & Người thao tác'));
        const history = v.history || [];
        if (!history.length) {
            histBox.appendChild(el('div', 'small text-muted', 'Chưa có lịch sử chuyển trạng thái được ghi nhận.'));
        } else {
            const tWrap = el('div', 'table-responsive');
            const table = el('table', 'table table-sm table-hover align-middle mb-0 small');
            const thead = el('thead', 'table-light');
            const htr = el('tr');
            ['Thời gian', 'Trạng thái trước', 'Trạng thái mới', 'Người thao tác', 'Ghi chú'].forEach(h => htr.appendChild(el('th', '', h)));
            thead.appendChild(htr);
            table.appendChild(thead);

            const tbody = el('tbody');
            history.forEach(step => {
                const tr = el('tr');
                tr.appendChild(el('td', 'text-nowrap', formatDateTime(step.at)));
                tr.appendChild(el('td', '', step.from ? labelOrderStatus(step.from) : '—'));
                tr.appendChild(el('td', 'fw-semibold', step.to ? labelOrderStatus(step.to) : '—'));
                tr.appendChild(el('td', '', step.by || 'Chưa ghi nhận'));
                tr.appendChild(el('td', '', step.note || '—'));
                tbody.appendChild(tr);
            });
            table.appendChild(tbody);
            tWrap.appendChild(table);
            histBox.appendChild(tWrap);
        }
        root.appendChild(histBox);

        body.replaceChildren(root);
    }

    function showActionConfirmPanel(host, v, act) {
        host.className = 'recon-confirm-panel mt-3';
        host.replaceChildren();

        const isAccept = act.code === 'ACCEPT';
        const targetLabel = labelOrderStatus(act.targetStatus);
        host.appendChild(el('div', 'fw-bold mb-2', `Xác nhận thao tác: ${act.label} → "${targetLabel}"`));

        const summary = el('ul', 'small mb-2 ps-3');
        summary.appendChild(el('li', '', `Đơn hàng: ${v.orderCode || '#' + v.orderId} · Phải trả: ${formatMoney(v.amountDue)} · Đã nhận: ${formatMoney(v.amountReceived)}`));
        if (Number(v.amountExcess) > 0) {
            summary.appendChild(el('li', 'text-danger fw-semibold',
                `Số tiền chuyển thừa: ${formatMoney(v.amountExcess)} (sẽ đánh dấu còn tiền thừa cần hoàn ngoài hệ thống sau khi xử lý).`));
        }
        if (isAccept) {
            summary.appendChild(el('li', '',
                'Hệ quả: Đơn chuyển sang "Chờ xác nhận", thanh toán chuyển sang "Đã thanh toán", tồn kho được giữ/xác nhận dưới khóa và ghi nhận người thao tác.'));
        } else {
            summary.appendChild(el('li', 'text-danger',
                `Hệ quả: Đơn chuyển sang "Đã hủy", nhả hàng giữ tạm; khoản đã nhận (${formatMoney(v.amountReceived)}) chuyển sang trạng thái chờ hoàn tiền ngoài hệ thống.`));
        }
        host.appendChild(summary);

        const form = el('form', 'd-flex flex-column gap-2');
        form.method = 'post';
        form.action = `/admin/orders/update-status/${v.orderId}`;

        const addHidden = (name, value) => {
            const inp = document.createElement('input');
            inp.type = 'hidden';
            inp.name = name;
            inp.value = value;
            form.appendChild(inp);
        };
        addHidden('_csrf', csrfToken);
        addHidden('status', act.targetStatus);
        addHidden('redirectTo', 'reconciliation');

        const noteInput = document.createElement('input');
        noteInput.type = 'text';
        noteInput.name = 'note';
        noteInput.maxLength = 250;
        noteInput.className = 'form-control form-control-sm';
        noteInput.placeholder = 'Ghi chú đối soát (tùy chọn, sẽ lưu vào lịch sử trạng thái)...';
        form.appendChild(noteInput);

        const btns = el('div', 'd-flex gap-2 flex-wrap');
        const submitBtn = el('button', isAccept ? 'btn btn-success btn-sm fw-semibold' : 'btn btn-danger btn-sm fw-semibold',
            `Xác nhận ${act.label}`);
        submitBtn.type = 'submit';
        const cancelBtn = el('button', 'btn btn-outline-secondary btn-sm', 'Hủy bỏ');
        cancelBtn.type = 'button';
        cancelBtn.addEventListener('click', () => {
            host.className = 'd-none';
            host.replaceChildren();
        });
        btns.append(submitBtn, cancelBtn);
        form.appendChild(btns);

        form.addEventListener('submit', e => {
            if (form.dataset.submitting === 'true') {
                e.preventDefault();
                return;
            }
            form.dataset.submitting = 'true';
            submitBtn.disabled = true;
            submitBtn.textContent = 'Đang xử lý...';
        });

        host.appendChild(form);
    }

    // ───────────────────────── Events & Init ─────────────────────────

    document.getElementById('stateFilterGroup').addEventListener('click', e => {
        const btn = e.target.closest('button[data-state]');
        if (!btn) return;
        document.querySelectorAll('#stateFilterGroup button').forEach(b => b.classList.remove('active'));
        btn.classList.add('active');
        state.reconState = btn.dataset.state || '';
        state.ordersPage = 0;
        loadOrders();
    });

    document.getElementById('filterOrdersForm').addEventListener('submit', e => {
        e.preventDefault();
        state.q = document.getElementById('filterOrderQ').value.trim();
        state.ordersPage = 0;
        loadOrders();
    });

    document.getElementById('btnLookupAnyOrder').addEventListener('click', () => {
        lookupOrder(document.getElementById('filterOrderQ').value);
    });

    document.getElementById('btnClearFilter').addEventListener('click', () => {
        document.getElementById('filterOrderQ').value = '';
        state.q = '';
        state.reconState = '';
        state.ordersPage = 0;
        document.querySelectorAll('#stateFilterGroup button').forEach((b, idx) => {
            b.classList.toggle('active', idx === 0);
        });
        loadOrders();
    });

    document.getElementById('filterCompletedForm').addEventListener('submit', e => {
        e.preventDefault();
        state.completedQ = document.getElementById('completedFilterQ').value.trim();
        state.completedMethod = document.getElementById('completedFilterMethod').value;
        state.completedFromDate = document.getElementById('completedFromDate').value;
        state.completedToDate = document.getElementById('completedToDate').value;
        state.completedPage = 0;
        loadCompleted();
    });

    document.getElementById('btnClearCompletedFilter').addEventListener('click', () => {
        document.getElementById('completedFilterQ').value = '';
        document.getElementById('completedFilterMethod').value = '';
        document.getElementById('completedFromDate').value = '';
        document.getElementById('completedToDate').value = '';
        state.completedQ = '';
        state.completedMethod = '';
        state.completedFromDate = '';
        state.completedToDate = '';
        state.completedPage = 0;
        loadCompleted();
    });

    document.getElementById('btnRefreshAll').addEventListener('click', () => {
        loadOrders();
        loadCompleted();
        loadUnmatched();
    });

    loadOrders();
    loadCompleted();
    loadUnmatched();

    const initialOrderId = document.body.getAttribute('data-initial-order-id');
    if (initialOrderId) {
        openOrderDetail(initialOrderId);
    }
})();
