(function () {
    'use strict';

    const API_BASE = '/admin/api/promotions';
    const vndFormatter = new Intl.NumberFormat('vi-VN');

    const STATUS_LABELS = {
        DRAFT: 'Nháp',
        SCHEDULED: 'Lên lịch',
        ACTIVE: 'Đang chạy',
        PAUSED: 'Tạm dừng',
        EXPIRED: 'Hết hạn',
        EXHAUSTED: 'Hết lượt'
    };

    const SCOPE_LABELS = {
        PRODUCT: 'Sản phẩm',
        CATEGORY: 'Danh mục',
        BRAND: 'Thương hiệu'
    };

    const OUTCOME_META = {
        APPLICABLE: { label: 'Áp dụng', cls: 'bg-success-subtle text-success border border-success-subtle' },
        NOT_BETTER_THAN_REGULAR: { label: 'Không rẻ hơn giá thường', cls: 'bg-secondary-subtle text-secondary border border-secondary-subtle' },
        EXCEEDS_MAX_DISCOUNT: { label: 'Vượt trần giảm 90%', cls: 'bg-danger-subtle text-danger border border-danger-subtle' }
    };

    const state = {
        statusFilter: '',
        keyword: '',
        page: 0,
        size: 15,
        catalogOptions: { categories: [], brands: [] },
        catalogProducts: [],
        editingCampaign: null,
        selectedScope: 'PRODUCT',
        selectedProducts: new Map(), // id -> { id, productCode, name, brandName, categoryName }
        legacyExtraCategoryIds: [],
        legacyExtraBrandIds: [],
        activateCampaignId: null,
        searchTimer: null
    };

    const csrfToken = document.querySelector('meta[name="_csrf"]')?.content || '';
    const csrfHeader = document.querySelector('meta[name="_csrf_header"]')?.content || 'X-CSRF-TOKEN';

    const campaignModalEl = document.getElementById('campaignModal');
    const activateModalEl = document.getElementById('activateModal');
    const previewModalEl = document.getElementById('previewModal');
    const usageModalEl = document.getElementById('usageModal');

    const campaignModal = new bootstrap.Modal(campaignModalEl);
    const activateModal = new bootstrap.Modal(activateModalEl);
    const previewModal = new bootstrap.Modal(previewModalEl);
    const usageModal = new bootstrap.Modal(usageModalEl);

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = String(text);
        return node;
    }

    function formatMoney(val) {
        if (val === null || val === undefined || val === '') return '—';
        const num = Number(val);
        if (Number.isNaN(num)) return String(val);
        return vndFormatter.format(Math.round(num)) + ' ₫';
    }

    function formatDiscount(type, value) {
        if (type === 'PERCENT') {
            return '-' + Number(value) + '%';
        }
        return '-' + formatMoney(value);
    }

    function formatDateTime(iso) {
        if (!iso) return '—';
        const parts = String(iso).split('T');
        if (parts.length < 2) return String(iso);
        const [y, m, d] = parts[0].split('-');
        const hm = parts[1].slice(0, 5);
        return `${d}/${m}/${y} ${hm}`;
    }

    function toInputLocalDateTime(isoOrDate) {
        if (!isoOrDate) return '';
        if (typeof isoOrDate === 'string') {
            return isoOrDate.slice(0, 16);
        }
        const pad = n => String(n).padStart(2, '0');
        return `${isoOrDate.getFullYear()}-${pad(isoOrDate.getMonth() + 1)}-${pad(isoOrDate.getDate())}T${pad(isoOrDate.getHours())}:${pad(isoOrDate.getMinutes())}`;
    }

    function showAlert(containerId, kind, text) {
        const box = document.getElementById(containerId);
        if (!box) return;
        box.className = `alert alert-${kind}`;
        box.textContent = text;
        box.classList.remove('d-none');
    }

    function hideAlert(containerId) {
        const box = document.getElementById(containerId);
        if (!box) return;
        box.classList.add('d-none');
        box.textContent = '';
    }

    function clearFieldErrors() {
        document.querySelectorAll('[data-error]').forEach(node => {
            node.textContent = '';
        });
    }

    function renderFieldErrors(fieldErrors) {
        clearFieldErrors();
        if (!fieldErrors) return;
        Object.entries(fieldErrors).forEach(([field, msg]) => {
            const target = document.querySelector(`[data-error="${field}"]`);
            if (target) target.textContent = msg;
        });
    }

    async function apiFetch(url, options = {}) {
        const opts = {
            credentials: 'same-origin',
            headers: {
                ...(options.body ? { 'Content-Type': 'application/json' } : {}),
                ...(options.method && options.method !== 'GET' && csrfToken ? { [csrfHeader]: csrfToken } : {}),
                ...(options.headers || {})
            },
            ...options
        };
        const resp = await fetch(url, opts);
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

    // ───────────────────────── Danh sách chiến dịch ─────────────────────────

    async function loadList() {
        hideAlert('pageAlert');
        const params = new URLSearchParams({ page: String(state.page), size: String(state.size) });
        if (state.statusFilter) params.set('status', state.statusFilter);
        if (state.keyword) params.set('q', state.keyword);

        try {
            const pageData = await apiFetch(`${API_BASE}?${params.toString()}`);
            renderTable(pageData);
        } catch (err) {
            showAlert('pageAlert', 'danger', err.message || 'Không thể tải danh sách chiến dịch.');
        }
    }

    function summarizeTargets(targets) {
        if (!targets || !targets.length) return { scopeLabel: '—', summary: 'Chưa có phạm vi' };
        const type = targets[0].type;
        const scopeLabel = SCOPE_LABELS[type] || type;
        const names = targets.map(t => t.name || `#${t.id}`);
        if (names.length === 1) {
            return { scopeLabel, summary: names[0] };
        }
        const previewNames = names.slice(0, 2).join(', ');
        const extra = names.length > 2 ? ` (+${names.length - 2})` : '';
        return { scopeLabel, summary: `${targets.length} mục: ${previewNames}${extra}` };
    }

    function renderTable(pageData) {
        const tbody = document.getElementById('promoTableBody');
        tbody.replaceChildren();

        const items = pageData.items || [];
        if (!items.length) {
            const tr = el('tr');
            const td = el('td', 'text-center text-muted py-4', 'Không có chiến dịch phù hợp.');
            td.colSpan = 7;
            tr.appendChild(td);
            tbody.appendChild(tr);
        } else {
            items.forEach(item => {
                tbody.appendChild(buildRow(item));
            });
        }

        document.getElementById('promoListSummary').textContent =
            `Tổng ${pageData.totalItems || 0} chiến dịch · Trang ${(pageData.page || 0) + 1}/${Math.max(1, pageData.totalPages || 1)}`;
        renderPagination(pageData.page || 0, pageData.totalPages || 0);
    }

    function buildRow(item) {
        const tr = el('tr');

        // 1. Name & audit
        const tdName = el('td');
        tdName.appendChild(el('div', 'fw-semibold', item.name));
        if (item.description) {
            tdName.appendChild(el('div', 'small text-muted text-truncate', item.description));
        }
        const meta = el('div', 'small text-secondary',
            `#${item.id} · Tạo: ${item.createdBy || '—'}${item.updatedBy ? ' · Sửa: ' + item.updatedBy : ''}`);
        tdName.appendChild(meta);
        tr.appendChild(tdName);

        // 2. Scope
        const tdScope = el('td');
        const targetInfo = summarizeTargets(item.targets);
        tdScope.appendChild(el('span', 'badge bg-light text-dark border me-1', targetInfo.scopeLabel));
        tdScope.appendChild(el('div', 'small text-muted mt-1', targetInfo.summary));
        tr.appendChild(tdScope);

        // 3. Discount & priority
        const tdDiscount = el('td');
        tdDiscount.appendChild(el('span', 'fw-bold text-danger', formatDiscount(item.discountType, item.discountValue)));
        tdDiscount.appendChild(el('div', 'small text-muted', `Ưu tiên: ${item.priority}`));
        tr.appendChild(tdDiscount);

        // 4. Time window
        const tdTime = el('td', 'small text-nowrap');
        tdTime.appendChild(el('div', '', `Từ: ${formatDateTime(item.startAt)}`));
        tdTime.appendChild(el('div', '', `Đến: ${formatDateTime(item.endAt)}`));
        tr.appendChild(tdTime);

        // 5. Status
        const tdStatus = el('td');
        const eff = item.effectiveStatus || item.status;
        tdStatus.appendChild(el('span', `badge promo-badge-${eff}`, STATUS_LABELS[eff] || eff));
        if (item.status === 'ACTIVE' && eff !== 'ACTIVE') {
            tdStatus.appendChild(el('div', 'small text-muted mt-1', 'Đã bật'));
        }
        tr.appendChild(tdStatus);

        // 6. Usage
        const tdUsage = el('td', 'small');
        const limitText = item.usageLimit === null || item.usageLimit === undefined ? 'Không giới hạn' : item.usageLimit;
        tdUsage.appendChild(el('div', 'fw-semibold', `${item.usedCount} / ${limitText}`));
        if (item.remainingUses !== null && item.remainingUses !== undefined) {
            tdUsage.appendChild(el('div', 'text-muted', `Còn: ${item.remainingUses}`));
        }
        tr.appendChild(tdUsage);

        // 7. Actions
        const tdAct = el('td', 'promo-actions-cell');
        const group = el('div', 'd-flex flex-wrap gap-1');

        const btnPreview = el('button', 'btn btn-sm btn-outline-primary', 'Xem trước');
        btnPreview.type = 'button';
        btnPreview.addEventListener('click', () => openPreviewModal(item));

        const btnUsage = el('button', 'btn btn-sm btn-outline-secondary', 'Lượt dùng');
        btnUsage.type = 'button';
        btnUsage.addEventListener('click', () => openUsageModal(item));

        const isRunningBase = item.status === 'ACTIVE';
        const btnEdit = el('button', isRunningBase ? 'btn btn-sm btn-outline-dark' : 'btn btn-sm btn-outline-warning',
            isRunningBase ? 'Xem chi tiết' : 'Sửa');
        btnEdit.type = 'button';
        btnEdit.addEventListener('click', () => openEditModal(item.id));

        group.append(btnPreview, btnUsage, btnEdit);

        if (item.status === 'ACTIVE') {
            const btnPause = el('button', 'btn btn-sm btn-warning', 'Tạm dừng');
            btnPause.type = 'button';
            btnPause.addEventListener('click', () => pauseCampaign(item.id));
            group.appendChild(btnPause);
        } else if (eff !== 'EXPIRED' && eff !== 'EXHAUSTED') {
            const btnActivate = el('button', 'btn btn-sm btn-success', 'Kích hoạt');
            btnActivate.type = 'button';
            btnActivate.addEventListener('click', () => openActivateModal(item));
            group.appendChild(btnActivate);
        }

        tdAct.appendChild(group);
        tr.appendChild(tdAct);

        return tr;
    }

    function renderPagination(current, total) {
        const ul = document.getElementById('promoPagination');
        ul.replaceChildren();
        if (total <= 1) return;

        const addPageBtn = (label, pageIdx, disabled, active) => {
            const li = el('li', `page-item${disabled ? ' disabled' : ''}${active ? ' active' : ''}`);
            const btn = el('button', 'page-link', label);
            btn.type = 'button';
            if (!disabled && !active) {
                btn.addEventListener('click', () => {
                    state.page = pageIdx;
                    loadList();
                });
            }
            li.appendChild(btn);
            ul.appendChild(li);
        };

        addPageBtn('Trước', current - 1, current <= 0, false);
        for (let i = 0; i < total; i++) {
            addPageBtn(String(i + 1), i, false, i === current);
        }
        addPageBtn('Sau', current + 1, current >= total - 1, false);
    }

    // ───────────────────────── Danh mục & Thương hiệu & Tìm SP ─────────────────────────

    async function ensureCatalogOptions() {
        const data = await apiFetch(`${API_BASE}/catalog/options`);
        state.catalogOptions = data || { categories: [], brands: [] };

        const fillSelect = (selectEl, items, emptyLabel, showCount) => {
            const currentVal = selectEl.value;
            selectEl.replaceChildren();
            selectEl.appendChild(el('option', '', emptyLabel));
            selectEl.firstChild.value = '';
            items.forEach(opt => {
                const suffix = showCount ? ` (${opt.productCount} SP${opt.active ? '' : ' - đang ẩn'})` : '';
                const option = el('option', '', `${opt.name}${suffix}`);
                option.value = String(opt.id);
                selectEl.appendChild(option);
            });
            if (currentVal) selectEl.value = currentVal;
        };

        fillSelect(document.getElementById('categorySelect'), state.catalogOptions.categories, '-- Chọn danh mục --', true);
        fillSelect(document.getElementById('brandSelect'), state.catalogOptions.brands, '-- Chọn thương hiệu --', true);
        fillSelect(document.getElementById('prodFilterCategory'), state.catalogOptions.categories, 'Tất cả danh mục', false);
        fillSelect(document.getElementById('prodFilterBrand'), state.catalogOptions.brands, 'Tất cả hãng', false);
    }

    async function searchProducts() {
        const q = document.getElementById('prodSearchInput').value.trim();
        const categoryId = document.getElementById('prodFilterCategory').value;
        const brandId = document.getElementById('prodFilterBrand').value;
        const stockFilter = state.prodStockFilter || '';
        const params = new URLSearchParams({ limit: stockFilter ? '100' : '40' });
        if (q) params.set('q', q);
        if (categoryId) params.set('categoryId', categoryId);
        if (brandId) params.set('brandId', brandId);
        if (stockFilter) params.set('stockFilter', stockFilter);

        const meta = document.getElementById('prodSearchMeta');
        meta.textContent = 'Đang tìm sản phẩm...';
        try {
            const rows = await apiFetch(`${API_BASE}/catalog/products?${params.toString()}`);
            state.catalogProducts = rows || [];
            renderProductResults();
        } catch (err) {
            meta.textContent = err.message || 'Lỗi tải danh sách sản phẩm.';
        }
    }

    function renderProductResults() {
        const container = document.getElementById('prodSearchResults');
        const meta = document.getElementById('prodSearchMeta');
        container.replaceChildren();

        const rows = state.catalogProducts || [];
        meta.textContent = `Hiển thị ${rows.length} sản phẩm`;
        if (!rows.length) {
            container.appendChild(el('div', 'p-3 text-center text-muted small', 'Không tìm thấy sản phẩm nào.'));
            return;
        }

        const locked = Boolean(state.editingCampaign && state.editingCampaign.status === 'ACTIVE');
        rows.forEach(p => {
            const row = el('label', 'catalog-product-row');
            const cb = document.createElement('input');
            cb.type = 'checkbox';
            cb.className = 'form-check-input mt-1 flex-shrink-0';
            cb.checked = state.selectedProducts.has(p.id);
            cb.disabled = locked;
            cb.addEventListener('change', () => {
                if (cb.checked) {
                    state.selectedProducts.set(p.id, p);
                } else {
                    state.selectedProducts.delete(p.id);
                }
                renderSelectedChips();
            });

            const info = el('div', 'flex-grow-1 min-w-0');
            const titleLine = el('div', 'fw-semibold small');
            titleLine.textContent = `${p.productCode ? '[' + p.productCode + '] ' : ''}${p.name}`;
            if (!p.active) {
                const badge = el('span', 'badge bg-secondary ms-1', 'Đang ẩn');
                titleLine.appendChild(badge);
            }
            if (p.deadStock90) {
                const deadBadge = el('span', 'badge bg-danger-subtle text-danger-emphasis border border-danger-subtle ms-1', 'Tồn đọng 90N');
                titleLine.appendChild(deadBadge);
            }
            const subLine = el('div', 'small text-muted');
            const stockNote = (p.availableStock !== undefined)
                ? ` · Tồn: ${p.availableStock} máy (30N: ${p.sold30d ?? 0} · 90N: ${p.sold90d ?? 0})`
                : '';
            subLine.textContent = `${p.brandName || 'Chưa rõ hãng'} · ${p.categoryName || 'Chưa rõ danh mục'} · Niêm yết: ${formatMoney(p.listPrice)} · Giá thường: ${formatMoney(p.regularPrice)}${stockNote}`;
            info.append(titleLine, subLine);

            row.append(cb, info);
            container.appendChild(row);
        });
    }

    function renderSelectedChips() {
        const container = document.getElementById('selectedProductsChips');
        const countEl = document.getElementById('selectedProductCount');
        container.replaceChildren();
        countEl.textContent = String(state.selectedProducts.size);

        if (state.selectedProducts.size === 0) {
            container.appendChild(el('span', 'text-muted small', 'Chưa chọn sản phẩm nào.'));
            return;
        }

        const locked = Boolean(state.editingCampaign && state.editingCampaign.status === 'ACTIVE');
        state.selectedProducts.forEach(p => {
            const chip = el('span', 'promo-chip');
            const label = el('span', '', `${p.productCode ? p.productCode + ' - ' : ''}${p.name || ('SP #' + p.id)}`);
            chip.appendChild(label);
            if (!locked) {
                const rm = el('button', '', '×');
                rm.type = 'button';
                rm.setAttribute('aria-label', 'Bỏ chọn');
                rm.addEventListener('click', () => {
                    state.selectedProducts.delete(p.id);
                    renderSelectedChips();
                    renderProductResults();
                });
                chip.appendChild(rm);
            }
            container.appendChild(chip);
        });
    }

    // ───────────────────────── Chọn kiểu phạm vi ─────────────────────────

    function setScope(scope) {
        state.selectedScope = scope;
        document.querySelectorAll('.scope-option').forEach(label => {
            const isMatch = label.dataset.scope === scope;
            label.classList.toggle('active', isMatch);
            const radio = label.querySelector('input[type="radio"]');
            if (radio) radio.checked = isMatch;
        });

        document.getElementById('panelProduct').classList.toggle('d-none', scope !== 'PRODUCT');
        document.getElementById('panelCategory').classList.toggle('d-none', scope !== 'CATEGORY');
        document.getElementById('panelBrand').classList.toggle('d-none', scope !== 'BRAND');
    }

    function collectTargets() {
        if (state.selectedScope === 'PRODUCT') {
            return Array.from(state.selectedProducts.keys()).map(id => ({ type: 'PRODUCT', id }));
        }
        if (state.selectedScope === 'CATEGORY') {
            const val = document.getElementById('categorySelect').value;
            if (!val) return [];
            const ids = [Number(val), ...state.legacyExtraCategoryIds.filter(id => id !== Number(val))];
            return ids.map(id => ({ type: 'CATEGORY', id }));
        }
        const val = document.getElementById('brandSelect').value;
        if (!val) return [];
        const ids = [Number(val), ...state.legacyExtraBrandIds.filter(id => id !== Number(val))];
        return ids.map(id => ({ type: 'BRAND', id }));
    }

    function buildRequestPayload(includeVersion) {
        const usageRaw = document.getElementById('fUsageLimit').value.trim();
        const priorityRaw = document.getElementById('fPriority').value.trim();
        const payload = {
            name: document.getElementById('fName').value,
            description: document.getElementById('fDescription').value,
            discountType: document.getElementById('fDiscountType').value,
            discountValue: document.getElementById('fDiscountValue').value === '' ? null : Number(document.getElementById('fDiscountValue').value),
            startAt: document.getElementById('fStartAt').value || null,
            endAt: document.getElementById('fEndAt').value || null,
            priority: priorityRaw === '' ? 0 : Number(priorityRaw),
            usageLimit: usageRaw === '' ? null : Number(usageRaw),
            targets: collectTargets()
        };
        if (includeVersion && state.editingCampaign) {
            payload.version = state.editingCampaign.version;
        }
        return payload;
    }

    // ───────────────────────── Mở Modal Tạo / Sửa ─────────────────────────

    function setFormReadOnly(readonly) {
        const fields = ['fName', 'fPriority', 'fUsageLimit', 'fDescription', 'fDiscountType', 'fDiscountValue', 'fStartAt', 'fEndAt',
            'categorySelect', 'brandSelect'];
        fields.forEach(id => {
            document.getElementById(id).disabled = readonly;
        });
        document.querySelectorAll('input[name="scopeType"]').forEach(r => { r.disabled = readonly; });
        document.getElementById('btnSaveCampaign').disabled = readonly;
        document.getElementById('btnClearSelectedProducts').classList.toggle('d-none', readonly);
        document.getElementById('btnSelectVisibleProducts').classList.toggle('d-none', readonly);
    }

    function updateDiscountHelper() {
        const t = document.getElementById('fDiscountType').value;
        document.getElementById('discountHelp').textContent = t === 'PERCENT'
            ? 'Phần trăm từ >0 đến 90% giá niêm yết (tối đa 2 chữ số thập phân).'
            : 'Số tiền giảm nguyên đồng (₫), phải nhỏ hơn 90% giá niêm yết của từng SP.';
    }

    async function openCreateModal() {
        state.editingCampaign = null;
        state.selectedProducts.clear();
        state.legacyExtraCategoryIds = [];
        state.legacyExtraBrandIds = [];
        clearFieldErrors();
        hideAlert('modalAlert');
        document.getElementById('activeLockBanner').classList.add('d-none');

        await ensureCatalogOptions();

        const now = new Date();
        now.setSeconds(0, 0);
        const end = new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000);

        document.getElementById('campaignModalTitle').textContent = 'Tạo chiến dịch giảm giá mới';
        document.getElementById('fName').value = '';
        document.getElementById('fDescription').value = '';
        document.getElementById('fDiscountType').value = 'PERCENT';
        document.getElementById('fDiscountValue').value = '';
        document.getElementById('fStartAt').value = toInputLocalDateTime(now);
        document.getElementById('fEndAt').value = toInputLocalDateTime(end);
        document.getElementById('fPriority').value = '0';
        document.getElementById('fUsageLimit').value = '';
        document.getElementById('categorySelect').value = '';
        document.getElementById('brandSelect').value = '';
        document.getElementById('btnSaveCampaign').textContent = 'Lưu nháp';
        document.getElementById('modalVersionNote').textContent = 'Tạo mới ở trạng thái Nháp (DRAFT) để kiểm tra trước khi kích hoạt.';
        document.getElementById('draftPreviewResult').textContent = 'Nhấn "Xem trước ngay" sau khi nhập mức giảm và chọn phạm vi áp dụng.';

        updateDiscountHelper();
        setScope('PRODUCT');
        setFormReadOnly(false);
        renderSelectedChips();
        await searchProducts();
        campaignModal.show();
    }

    async function openEditModal(id) {
        clearFieldErrors();
        hideAlert('modalAlert');
        await ensureCatalogOptions();

        try {
            const c = await apiFetch(`${API_BASE}/${id}`);
            state.editingCampaign = c;
            state.selectedProducts.clear();
            state.legacyExtraCategoryIds = [];
            state.legacyExtraBrandIds = [];

            document.getElementById('campaignModalTitle').textContent = `Chiến dịch #${c.id}: ${c.name}`;
            document.getElementById('fName').value = c.name || '';
            document.getElementById('fDescription').value = c.description || '';
            document.getElementById('fDiscountType').value = c.discountType || 'PERCENT';
            document.getElementById('fDiscountValue').value = c.discountValue ?? '';
            document.getElementById('fStartAt').value = toInputLocalDateTime(c.startAt);
            document.getElementById('fEndAt').value = toInputLocalDateTime(c.endAt);
            document.getElementById('fPriority').value = c.priority ?? 0;
            document.getElementById('fUsageLimit').value = c.usageLimit ?? '';
            document.getElementById('btnSaveCampaign').textContent = 'Lưu thay đổi';
            document.getElementById('modalVersionNote').textContent =
                `Phiên bản v${c.version} · Trạng thái gốc: ${c.status} (${STATUS_LABELS[c.effectiveStatus] || c.effectiveStatus})`;
            updateDiscountHelper();

            const targets = c.targets || [];
            const firstType = targets.length ? targets[0].type : 'PRODUCT';
            setScope(firstType);

            if (firstType === 'PRODUCT') {
                targets.forEach(t => {
                    state.selectedProducts.set(t.id, { id: t.id, name: t.name || `Sản phẩm #${t.id}`, productCode: '' });
                });
            } else if (firstType === 'CATEGORY') {
                document.getElementById('categorySelect').value = targets[0] ? String(targets[0].id) : '';
                if (targets.length > 1) {
                    state.legacyExtraCategoryIds = targets.slice(1).map(t => t.id);
                }
            } else if (firstType === 'BRAND') {
                document.getElementById('brandSelect').value = targets[0] ? String(targets[0].id) : '';
                if (targets.length > 1) {
                    state.legacyExtraBrandIds = targets.slice(1).map(t => t.id);
                }
            }

            const isLockedActive = c.status === 'ACTIVE';
            document.getElementById('activeLockBanner').classList.toggle('d-none', !isLockedActive);
            setFormReadOnly(isLockedActive);

            renderSelectedChips();
            await searchProducts();
            campaignModal.show();
            await runDraftPreview();
        } catch (err) {
            showAlert('pageAlert', 'danger', err.message || 'Không thể tải thông tin chiến dịch.');
        }
    }

    // ───────────────────────── Xem trước & Xung đột ─────────────────────────

    function buildPreviewAndConflictsNode(preview, conflicts, maxRows) {
        const wrap = el('div');

        // Summary line
        const summary = el('div', 'd-flex flex-wrap gap-2 align-items-center mb-2');
        summary.appendChild(el('span', 'badge bg-primary-subtle text-primary border border-primary-subtle',
            `Tổng SP phạm vi: ${preview.totalProducts}`));
        summary.appendChild(el('span', 'badge bg-success-subtle text-success border border-success-subtle',
            `Được giảm thêm: ${preview.applicableProducts}`));
        const notApplied = Math.max(0, (preview.totalProducts || 0) - (preview.applicableProducts || 0));
        if (notApplied > 0) {
            summary.appendChild(el('span', 'badge bg-secondary-subtle text-secondary border border-secondary-subtle',
                `Không đổi giá: ${notApplied}`));
        }
        if (preview.truncated) {
            summary.appendChild(el('span', 'small text-muted', '(Danh sách xem trước giới hạn 200 SP đầu)'));
        }
        wrap.appendChild(summary);

        // Conflicts
        if (conflicts && conflicts.length > 0) {
            const cAlert = el('div', 'alert alert-warning py-2 px-3 mb-2');
            const title = el('div', 'fw-semibold small mb-1',
                `Phát hiện ${conflicts.length} chiến dịch trùng thời gian & sản phẩm (không bị cấm – khách luôn nhận giá thấp nhất):`);
            cAlert.appendChild(title);
            const ul = el('ul', 'mb-0 small ps-3');
            conflicts.forEach(cf => {
                const li = el('li');
                const statusTxt = STATUS_LABELS[cf.effectiveStatus] || cf.effectiveStatus;
                li.textContent = `#${cf.campaignId} "${cf.name}" (${statusTxt}) · ${cf.sharedProducts} SP trùng · ${formatDateTime(cf.overlapFrom)} → ${formatDateTime(cf.overlapTo)}`;
                if (cf.samples && cf.samples.length > 0) {
                    const s = cf.samples[0];
                    const winText = s.winnerCampaignId === null
                        ? 'Giá thường thắng'
                        : (s.winnerCampaignId === cf.campaignId ? `Chiến dịch #${cf.campaignId} thắng` : 'Chiến dịch này thắng');
                    li.textContent += ` · Ví dụ "${s.productName}": ${formatMoney(s.thisPrice)} vs ${formatMoney(s.otherPrice)} (${winText})`;
                }
                ul.appendChild(li);
            });
            cAlert.appendChild(ul);
            wrap.appendChild(cAlert);
        } else {
            wrap.appendChild(el('div', 'small text-success mb-2', 'Không phát hiện trùng lặp với chiến dịch khác.'));
        }

        // Rows table
        const rows = (preview.rows || []).slice(0, maxRows || 200);
        if (!rows.length) {
            wrap.appendChild(el('div', 'text-muted small', 'Không có sản phẩm nào trong phạm vi này.'));
            return wrap;
        }

        const tWrap = el('div', 'table-responsive promo-preview-table-wrap border rounded bg-white');
        const table = el('table', 'table table-sm table-striped align-middle mb-0 small');
        const thead = el('thead', 'table-light');
        const headTr = el('tr');
        ['Sản phẩm', 'Hiển thị', 'Giá niêm yết', 'Giá thường', 'Giá chiến dịch', 'Kết quả'].forEach(h => {
            headTr.appendChild(el('th', '', h));
        });
        thead.appendChild(headTr);
        table.appendChild(thead);

        const tbody = el('tbody');
        rows.forEach(r => {
            const tr = el('tr');
            tr.appendChild(el('td', 'fw-semibold', r.productName));
            tr.appendChild(el('td', '', r.visible ? 'Đang bán' : 'Đang ẩn'));
            tr.appendChild(el('td', 'text-nowrap', formatMoney(r.listPrice)));
            tr.appendChild(el('td', 'text-nowrap', formatMoney(r.regularPrice)));
            tr.appendChild(el('td', 'text-nowrap fw-semibold text-danger', formatMoney(r.campaignPrice)));
            const om = OUTCOME_META[r.outcome] || { label: r.outcome, cls: 'bg-light text-dark' };
            const tdOut = el('td');
            tdOut.appendChild(el('span', `badge ${om.cls}`, om.label));
            tr.appendChild(tdOut);
            tbody.appendChild(tr);
        });
        table.appendChild(tbody);
        tWrap.appendChild(table);
        wrap.appendChild(tWrap);

        if ((preview.rows || []).length > rows.length) {
            wrap.appendChild(el('div', 'small text-muted mt-1', `Đang hiển thị ${rows.length}/${preview.rows.length} dòng đầu.`));
        }

        return wrap;
    }

    async function runDraftPreview() {
        clearFieldErrors();
        hideAlert('modalAlert');
        const box = document.getElementById('draftPreviewResult');
        box.textContent = 'Đang tính giá xem trước...';

        const payload = buildRequestPayload(false);
        const query = state.editingCampaign ? `?excludeId=${state.editingCampaign.id}` : '';
        try {
            const data = await apiFetch(`${API_BASE}/preview${query}`, {
                method: 'POST',
                body: JSON.stringify(payload)
            });
            box.replaceChildren(buildPreviewAndConflictsNode(data.preview, data.conflicts, 50));
        } catch (err) {
            if (err.data && err.data.fieldErrors) {
                renderFieldErrors(err.data.fieldErrors);
            }
            box.replaceChildren(el('div', 'text-danger small', err.message || 'Chưa thể xem trước. Vui lòng kiểm tra dữ liệu.'));
        }
    }

    // ───────────────────────── Lưu / Kích hoạt / Tạm dừng ─────────────────────────

    async function saveCampaign() {
        clearFieldErrors();
        hideAlert('modalAlert');

        const isEdit = Boolean(state.editingCampaign);
        const url = isEdit ? `${API_BASE}/${state.editingCampaign.id}` : API_BASE;
        const method = isEdit ? 'PUT' : 'POST';
        const payload = buildRequestPayload(isEdit);

        const btn = document.getElementById('btnSaveCampaign');
        btn.disabled = true;
        try {
            const saved = await apiFetch(url, { method, body: JSON.stringify(payload) });
            campaignModal.hide();
            showAlert('pageAlert', 'success', isEdit
                ? `Đã cập nhật chiến dịch "${saved.name}" (v${saved.version}).`
                : `Đã tạo chiến dịch nháp "${saved.name}". Hãy xem trước rồi kích hoạt khi sẵn sàng.`);
            await loadList();
        } catch (err) {
            if (err.data && err.data.fieldErrors) {
                renderFieldErrors(err.data.fieldErrors);
            }
            if (err.data && err.data.code === 'STALE_VERSION') {
                showAlert('modalAlert', 'warning', `${err.message} Nhấn "Đóng" rồi mở lại chiến dịch để lấy dữ liệu mới nhất.`);
            } else {
                showAlert('modalAlert', 'danger', err.message || 'Không thể lưu chiến dịch.');
            }
        } finally {
            if (!state.editingCampaign || state.editingCampaign.status !== 'ACTIVE') {
                btn.disabled = false;
            }
        }
    }

    async function pauseCampaign(id, reopenEditModal) {
        hideAlert('pageAlert');
        hideAlert('modalAlert');
        try {
            const updated = await apiFetch(`${API_BASE}/${id}/pause`, { method: 'POST' });
            showAlert('pageAlert', 'success', `Đã tạm dừng chiến dịch "${updated.name}".`);
            await loadList();
            if (reopenEditModal) {
                await openEditModal(id);
            }
        } catch (err) {
            if (reopenEditModal) {
                showAlert('modalAlert', 'danger', err.message || 'Không thể tạm dừng chiến dịch.');
            } else {
                showAlert('pageAlert', 'danger', err.message || 'Không thể tạm dừng chiến dịch.');
            }
        }
    }

    async function openActivateModal(item) {
        state.activateCampaignId = item.id;
        document.getElementById('activateModalTitle').textContent = `Kích hoạt chiến dịch: ${item.name}`;
        const body = document.getElementById('activateModalBody');
        body.textContent = 'Đang tải xem trước sản phẩm và xung đột...';
        document.getElementById('btnConfirmActivate').disabled = true;
        activateModal.show();

        try {
            const [preview, conflicts] = await Promise.all([
                apiFetch(`${API_BASE}/${item.id}/preview`),
                apiFetch(`${API_BASE}/${item.id}/conflicts`)
            ]);
            const wrap = el('div');
            const intro = el('div', 'mb-2 small');
            intro.textContent = `Chiến dịch giảm ${formatDiscount(item.discountType, item.discountValue)} · Hiệu lực ${formatDateTime(item.startAt)} → ${formatDateTime(item.endAt)}.`;
            wrap.appendChild(intro);
            wrap.appendChild(buildPreviewAndConflictsNode(preview, conflicts, 15));
            body.replaceChildren(wrap);
            document.getElementById('btnConfirmActivate').disabled = false;
        } catch (err) {
            body.replaceChildren(el('div', 'alert alert-danger mb-0', err.message || 'Không tải được dữ liệu xem trước.'));
        }
    }

    async function confirmActivate() {
        if (!state.activateCampaignId) return;
        const btn = document.getElementById('btnConfirmActivate');
        btn.disabled = true;
        try {
            const activated = await apiFetch(`${API_BASE}/${state.activateCampaignId}/activate`, { method: 'POST' });
            activateModal.hide();
            showAlert('pageAlert', 'success', `Đã kích hoạt chiến dịch "${activated.name}".`);
            await loadList();
        } catch (err) {
            const body = document.getElementById('activateModalBody');
            body.prepend(el('div', 'alert alert-danger', err.message || 'Không thể kích hoạt chiến dịch.'));
            btn.disabled = false;
        }
    }

    async function openPreviewModal(item) {
        document.getElementById('previewModalTitle').textContent = `Xem trước: ${item.name}`;
        const body = document.getElementById('previewModalBody');
        body.textContent = 'Đang tải dữ liệu...';
        previewModal.show();
        try {
            const [preview, conflicts] = await Promise.all([
                apiFetch(`${API_BASE}/${item.id}/preview`),
                apiFetch(`${API_BASE}/${item.id}/conflicts`)
            ]);
            body.replaceChildren(buildPreviewAndConflictsNode(preview, conflicts, 200));
        } catch (err) {
            body.replaceChildren(el('div', 'alert alert-danger mb-0', err.message || 'Không tải được xem trước.'));
        }
    }

    async function openUsageModal(item, page = 0) {
        document.getElementById('usageModalTitle').textContent = `Lượt dùng: ${item.name}`;
        const body = document.getElementById('usageModalBody');
        body.textContent = 'Đang tải lịch sử lượt dùng...';
        if (page === 0) usageModal.show();

        try {
            const u = await apiFetch(`${API_BASE}/${item.id}/usage?page=${page}`);
            const wrap = el('div');

            const stats = el('div', 'row g-2 mb-3');
            const makeStat = (label, val) => {
                const col = el('div', 'col-6 col-md-3');
                const card = el('div', 'border rounded p-2 bg-light');
                card.appendChild(el('div', 'small text-muted', label));
                card.appendChild(el('div', 'fw-bold', val));
                col.appendChild(card);
                return col;
            };
            stats.append(
                makeStat('Đã dùng / Giới hạn', `${u.usedCount} / ${u.usageLimit ?? 'Không giới hạn'}`),
                makeStat('Đơn hàng ghi nhận', String(u.recordedOrders)),
                makeStat('Tổng số máy', String(u.units)),
                makeStat('Tổng tiền đã giảm thêm', formatMoney(u.discountGiven))
            );
            wrap.appendChild(stats);

            if (!u.rows || !u.rows.length) {
                wrap.appendChild(el('div', 'text-muted small', 'Chưa có đơn hàng nào sử dụng chiến dịch này.'));
            } else {
                const tWrap = el('div', 'table-responsive border rounded');
                const table = el('table', 'table table-sm align-middle mb-0 small');
                const thead = el('thead', 'table-light');
                const htr = el('tr');
                ['Mã đơn (ID)', 'User ID', 'Số lượng SP', 'Tiền giảm thêm', 'Thời gian'].forEach(h => htr.appendChild(el('th', '', h)));
                thead.appendChild(htr);
                table.appendChild(thead);

                const tbody = el('tbody');
                u.rows.forEach(r => {
                    const tr = el('tr');
                    tr.appendChild(el('td', 'fw-semibold', `#${r.orderId}`));
                    tr.appendChild(el('td', '', String(r.userId)));
                    tr.appendChild(el('td', '', String(r.units)));
                    tr.appendChild(el('td', 'text-danger fw-semibold', formatMoney(r.discountAmount)));
                    tr.appendChild(el('td', '', formatDateTime(r.createdAt)));
                    tbody.appendChild(tr);
                });
                table.appendChild(tbody);
                tWrap.appendChild(table);
                wrap.appendChild(tWrap);
            }

            if (u.totalPages > 1) {
                const pager = el('div', 'd-flex justify-content-between align-items-center mt-2 small');
                pager.appendChild(el('span', 'text-muted', `Trang ${u.page + 1}/${u.totalPages}`));
                const btns = el('div', 'btn-group btn-group-sm');
                const prev = el('button', 'btn btn-outline-secondary', 'Trước');
                prev.type = 'button';
                prev.disabled = u.page <= 0;
                prev.addEventListener('click', () => openUsageModal(item, u.page - 1));
                const next = el('button', 'btn btn-outline-secondary', 'Sau');
                next.type = 'button';
                next.disabled = u.page >= u.totalPages - 1;
                next.addEventListener('click', () => openUsageModal(item, u.page + 1));
                btns.append(prev, next);
                pager.appendChild(btns);
                wrap.appendChild(pager);
            }

            body.replaceChildren(wrap);
        } catch (err) {
            body.replaceChildren(el('div', 'alert alert-danger mb-0', err.message || 'Không tải được lịch sử lượt dùng.'));
        }
    }

    // ───────────────────────── Sự kiện ─────────────────────────

    document.getElementById('statusFilterGroup').addEventListener('click', e => {
        const btn = e.target.closest('button[data-status]');
        if (!btn) return;
        document.querySelectorAll('#statusFilterGroup button').forEach(b => b.classList.remove('active'));
        btn.classList.add('active');
        state.statusFilter = btn.dataset.status || '';
        state.page = 0;
        loadList();
    });

    document.getElementById('filterForm').addEventListener('submit', e => {
        e.preventDefault();
        state.keyword = document.getElementById('filterKeyword').value.trim();
        state.page = 0;
        loadList();
    });

    document.getElementById('btnRefreshList').addEventListener('click', () => loadList());
    document.getElementById('btnCreatePromo').addEventListener('click', () => openCreateModal());
    document.getElementById('fDiscountType').addEventListener('change', updateDiscountHelper);

    document.querySelectorAll('#scopeSelector input[name="scopeType"]').forEach(radio => {
        radio.addEventListener('change', () => setScope(radio.value));
    });

    document.getElementById('btnSearchProducts').addEventListener('click', () => searchProducts());
    document.getElementById('prodFilterCategory').addEventListener('change', () => searchProducts());
    document.getElementById('prodFilterBrand').addEventListener('change', () => searchProducts());
    const stockFilterGroup = document.getElementById('prodStockFilterGroup');
    if (stockFilterGroup) {
        stockFilterGroup.addEventListener('click', e => {
            const btn = e.target.closest('button[data-stock-filter]');
            if (!btn) return;
            stockFilterGroup.querySelectorAll('button[data-stock-filter]').forEach(b => b.classList.remove('active'));
            btn.classList.add('active');
            state.prodStockFilter = btn.dataset.stockFilter || '';
            searchProducts();
        });
    }
    document.getElementById('prodSearchInput').addEventListener('input', () => {
        clearTimeout(state.searchTimer);
        state.searchTimer = setTimeout(searchProducts, 250);
    });

    document.getElementById('btnSelectVisibleProducts').addEventListener('click', () => {
        if (state.editingCampaign && state.editingCampaign.status === 'ACTIVE') return;
        (state.catalogProducts || []).forEach(p => state.selectedProducts.set(p.id, p));
        renderSelectedChips();
        renderProductResults();
    });

    document.getElementById('btnClearSelectedProducts').addEventListener('click', () => {
        if (state.editingCampaign && state.editingCampaign.status === 'ACTIVE') return;
        state.selectedProducts.clear();
        renderSelectedChips();
        renderProductResults();
    });

    document.getElementById('btnDraftPreview').addEventListener('click', () => runDraftPreview());
    document.getElementById('btnSaveCampaign').addEventListener('click', () => saveCampaign());
    document.getElementById('btnConfirmActivate').addEventListener('click', () => confirmActivate());
    document.getElementById('btnPauseFromModal').addEventListener('click', () => {
        if (state.editingCampaign) {
            pauseCampaign(state.editingCampaign.id, true);
        }
    });

    loadList();
})();
