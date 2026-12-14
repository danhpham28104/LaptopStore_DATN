/**
 * [DEMO-5C-1A] Bộ điều khiển giao diện chọn voucher thông minh dùng chung cho Checkout giỏ hàng và Mua ngay.
 * Không lưu trạng thái toàn cục; mọi quyết định hợp lệ và mức giảm do Backend (/api/voucher/*) tính toán.
 */
(function () {
  document.addEventListener("DOMContentLoaded", function () {
    const section = document.getElementById("smartVoucherSection");
    const input = document.getElementById("voucherInput");
    const msg = document.getElementById("voucherMessage");
    const discountDisplay = document.getElementById("discountDisplay");
    const totalDisplay = document.getElementById("totalDisplay");
    const applyBtn = document.getElementById("applyVoucherBtn");
    const clearBtn = document.getElementById("clearVoucherBtn");
    const expectedDiscountInput = document.getElementById("expectedDiscountInput");
    if (!section || !input || !applyBtn || !clearBtn || !discountDisplay || !totalDisplay) return;

    const initialSubtotal = Number(section.dataset.subtotal || "0");
    const productId = section.dataset.productId || "";
    const variantId = section.dataset.variantId || "";
    const quantity = section.dataset.quantity || "1";

    const activeCard = document.getElementById("activeVoucherCard");
    const activeCodeEl = document.getElementById("activeVoucherCode");
    const activeSourceBadge = document.getElementById("activeVoucherSourceBadge");
    const activeModeBadge = document.getElementById("activeVoucherModeBadge");
    const activeSavingsEl = document.getElementById("activeVoucherSavings");
    const noneNotice = document.getElementById("noneVoucherNotice");
    const toggleListBtn = document.getElementById("toggleVoucherListBtn");
    const switchVoucherBtn = document.getElementById("switchVoucherBtn");
    const pickerPanel = document.getElementById("voucherPickerPanel");
    const optionsList = document.getElementById("voucherOptionsList");
    const noVoucherBtn = document.getElementById("noVoucherBtn");
    const reAutoSelectBtn = document.getElementById("reAutoSelectBtn");

    let appliedVoucherCode = (input.value || "").trim();

    function formatVnd(val) {
      const n = Math.round(Number(val || 0));
      return n.toLocaleString("vi-VN") + " ₫";
    }

    function escapeHtml(str) {
      return String(str || "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
    }

    function getCsrfToken() {
      const csrfEl = document.querySelector('input[name="_csrf"]');
      return csrfEl ? csrfEl.value : "";
    }

    function setVoucherStatus(text, cssClass) {
      if (!msg) return;
      msg.textContent = "";
      if (!text) return;
      const span = document.createElement("span");
      span.className = cssClass || "";
      span.textContent = text;
      msg.appendChild(span);
    }

    function buildCheckUrl(code) {
      let url = `/api/voucher/check?code=${encodeURIComponent(code)}&savePreference=true`;
      if (productId) {
        url += `&productId=${encodeURIComponent(productId)}&quantity=${encodeURIComponent(quantity)}`;
        if (variantId) url += `&variantId=${encodeURIComponent(variantId)}`;
      }
      return url;
    }

    function renderActiveCard(summary) {
      if (!activeCard) return;
      const active = summary && summary.activeOption ? summary.activeOption : null;
      if (!active) {
        activeCard.classList.add("d-none");
        if (noneNotice) {
          noneNotice.classList.toggle("d-none", !(summary && summary.selectionMode === "NONE"));
        }
        return;
      }

      if (noneNotice) noneNotice.classList.add("d-none");
      activeCard.classList.remove("d-none");
      if (activeCodeEl) activeCodeEl.textContent = active.code || "";
      if (activeSourceBadge) {
        activeSourceBadge.textContent = active.sourceLabel || "";
        activeSourceBadge.className = "badge " + (active.source === "OWNED"
          ? "bg-primary text-white"
          : "bg-info-subtle text-info-emphasis border border-info-subtle");
      }
      if (activeModeBadge) {
        const isAuto = summary.selectionMode === "AUTO";
        activeModeBadge.textContent = isAuto ? "Hệ thống tự chọn" : "Bạn đã chọn";
        activeModeBadge.className = "badge " + (isAuto ? "bg-success text-white" : "bg-secondary text-white");
      }
      if (activeSavingsEl) {
        activeSavingsEl.innerHTML =
          `Tiết kiệm: <strong class="text-success">${formatVnd(active.actualDiscount)}</strong> · ` +
          `Tổng thanh toán: <strong class="text-primary">${formatVnd(active.finalTotal)}</strong>`;
      }
    }

    function renderOptionsList(summary) {
      if (!optionsList || !summary || !Array.isArray(summary.options)) return;
      const activeId = summary.activeOption ? summary.activeOption.voucherId : null;
      const html = summary.options.map(opt => {
        const isSelected = opt.applicable && activeId !== null && opt.voucherId === activeId;
        const cardClass = !opt.applicable
          ? "bg-light opacity-75"
          : (isSelected ? "border-primary bg-primary-subtle bg-opacity-10" : "bg-white");
        const srcBadge = opt.source === "OWNED"
          ? `<span class="badge bg-primary text-white">${escapeHtml(opt.sourceLabel)}</span>`
          : `<span class="badge bg-info-subtle text-info-emphasis border border-info-subtle">${escapeHtml(opt.sourceLabel)}</span>`;
        const modeBadge = opt.autoSelected
          ? `<span class="badge bg-success text-white">Hệ thống tự chọn</span>`
          : (isSelected ? `<span class="badge bg-secondary text-white">Đang chọn</span>` : "");
        const descHtml = opt.description ? `<div class="small text-muted mb-1">${escapeHtml(opt.description)}</div>` : "";
        const expText = opt.endDate
          ? "HSD: " + new Date(opt.endDate).toLocaleString("vi-VN", {
              day: "2-digit", month: "2-digit", year: "numeric", hour: "2-digit", minute: "2-digit"
            })
          : "HSD: Không giới hạn";
        const detailHtml = opt.applicable
          ? `<div class="small text-success fw-semibold mt-1">Tiết kiệm ${formatVnd(opt.actualDiscount)} · Còn <span class="text-primary">${formatVnd(opt.finalTotal)}</span></div>`
          : `<div class="small text-danger mt-1"><i class="bi bi-info-circle me-1"></i>${escapeHtml(opt.reason || "Chưa đủ điều kiện")}</div>`;
        const actionHtml = opt.applicable
          ? `<button type="button" class="btn btn-sm voucher-choose-btn ${isSelected ? "btn-primary" : "btn-outline-primary"}" data-code="${escapeHtml(opt.code)}">${isSelected ? "Đang chọn" : "Chọn"}</button>`
          : `<button type="button" class="btn btn-sm btn-outline-secondary" disabled>Không đủ điều kiện</button>`;

        return `
          <div class="border rounded-3 p-3 voucher-option-item ${cardClass}" data-voucher-code="${escapeHtml(opt.code)}">
            <div class="d-flex flex-wrap justify-content-between align-items-start gap-2">
              <div class="min-w-0 flex-grow-1">
                <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
                  <strong class="text-dark">${escapeHtml(opt.code)}</strong>
                  ${srcBadge}
                  ${modeBadge}
                </div>
                ${descHtml}
                <div class="small text-muted">${escapeHtml(expText)}</div>
                ${detailHtml}
              </div>
              <div class="flex-shrink-0">${actionHtml}</div>
            </div>
          </div>`;
      }).join("");
      optionsList.innerHTML = html;
      bindChooseButtons();
    }

    function applySummaryToUi(summary, statusText, statusClass) {
      const subtotal = summary && typeof summary.subtotal === "number" ? summary.subtotal : initialSubtotal;
      const active = summary && summary.activeOption ? summary.activeOption : null;
      if (active) {
        input.value = active.code || "";
        appliedVoucherCode = input.value.trim();
        const discount = Number(active.actualDiscount || 0);
        const finalTotal = typeof active.finalTotal === "number" ? active.finalTotal : Math.max(0, subtotal - discount);
        discountDisplay.innerText = formatVnd(discount);
        totalDisplay.innerText = formatVnd(finalTotal);
        if (expectedDiscountInput) expectedDiscountInput.value = String(discount);
        clearBtn.style.display = "inline-block";
      } else {
        input.value = "";
        appliedVoucherCode = "";
        discountDisplay.innerText = "0 ₫";
        totalDisplay.innerText = formatVnd(subtotal);
        if (expectedDiscountInput) expectedDiscountInput.value = "";
        clearBtn.style.display = "none";
      }
      renderActiveCard(summary);
      renderOptionsList(summary);
      if (statusText !== undefined) {
        setVoucherStatus(statusText, statusClass);
      }
    }

    function savePreference(mode, code) {
      const payload = {
        mode: mode,
        code: code || null,
        productId: productId ? Number(productId) : null,
        variantId: variantId ? Number(variantId) : null,
        quantity: Number(quantity || "1")
      };
      return fetch("/api/voucher/preference", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-CSRF-TOKEN": getCsrfToken()
        },
        body: JSON.stringify(payload)
      })
        .then(res => res.json())
        .then(data => {
          if (data && data.valid && data.summary) {
            const active = data.summary.activeOption;
            if (active) {
              applySummaryToUi(
                data.summary,
                `${data.message || "Áp dụng mã thành công!"} (Giảm: ${formatVnd(active.actualDiscount)})`,
                "text-success fw-bold"
              );
            } else {
              applySummaryToUi(data.summary, data.message || "", "text-muted small");
            }
          } else if (data && data.message) {
            setVoucherStatus(data.message, "text-danger");
          }
          return data;
        })
        .catch(() => {
          setVoucherStatus("Không thể cập nhật lựa chọn voucher lúc này.", "text-danger");
        });
    }

    function bindChooseButtons() {
      if (!optionsList) return;
      optionsList.querySelectorAll(".voucher-choose-btn").forEach(btn => {
        btn.addEventListener("click", function () {
          const code = this.getAttribute("data-code");
          if (code) savePreference("MANUAL", code);
        });
      });
    }

    bindChooseButtons();

    function togglePicker(forceShow) {
      if (!pickerPanel) return;
      if (forceShow === true) {
        pickerPanel.classList.remove("d-none");
      } else {
        pickerPanel.classList.toggle("d-none");
      }
    }

    if (toggleListBtn) {
      toggleListBtn.addEventListener("click", () => togglePicker());
    }
    if (switchVoucherBtn) {
      switchVoucherBtn.addEventListener("click", () => togglePicker(true));
    }
    if (noVoucherBtn) {
      noVoucherBtn.addEventListener("click", () => savePreference("NONE", null));
    }
    if (reAutoSelectBtn) {
      reAutoSelectBtn.addEventListener("click", () => savePreference("AUTO", null));
    }

    // [DEMO-4F / U-4F-3] Đổi mã thủ công → xóa expectedDiscount, reset hiển thị & nhắc bấm Áp dụng lại
    input.addEventListener("input", function () {
      if (expectedDiscountInput) expectedDiscountInput.value = "";
      discountDisplay.innerText = "0 ₫";
      totalDisplay.innerText = formatVnd(initialSubtotal);
      clearBtn.style.display = "none";
      if (activeCard) activeCard.classList.add("d-none");

      const current = input.value.trim();
      if (current === "") {
        appliedVoucherCode = "";
        setVoucherStatus("", "");
      } else if (appliedVoucherCode !== "") {
        setVoucherStatus("Mã giảm giá đã thay đổi. Vui lòng bấm Áp dụng lại để xem mức giảm trước khi đặt hàng.", "text-warning-emphasis fw-semibold small");
      } else {
        setVoucherStatus("Mã chưa được áp dụng. Vui lòng bấm Áp dụng để kiểm tra mức giảm trước khi đặt hàng.", "text-muted small");
      }
    });

    applyBtn.addEventListener("click", function () {
      const code = input.value.trim();
      if (code === "") {
        setVoucherStatus("Vui lòng nhập mã!", "text-danger");
        return;
      }

      applyBtn.disabled = true;
      fetch(buildCheckUrl(code))
        .then(res => res.json())
        .then(data => {
          const serverSubtotal = (typeof data.subtotal === "number") ? data.subtotal : initialSubtotal;
          if (!data.valid) {
            appliedVoucherCode = "";
            setVoucherStatus(data.message || "Mã giảm giá không hợp lệ.", "text-danger");
            discountDisplay.innerText = "0 ₫";
            totalDisplay.innerText = formatVnd(serverSubtotal);
            clearBtn.style.display = "none";
            if (expectedDiscountInput) expectedDiscountInput.value = "";
            if (activeCard) activeCard.classList.add("d-none");
          } else if (data.summary) {
            const discount = Number(data.discount || 0);
            applySummaryToUi(
              data.summary,
              `${data.message || "Áp dụng mã giảm giá thành công!"} (Giảm: ${formatVnd(discount)})`,
              "text-success fw-bold"
            );
          } else {
            const discount = Number(data.discount || 0);
            const total = (typeof data.finalTotal === "number") ? data.finalTotal : (serverSubtotal - discount);
            appliedVoucherCode = code;
            setVoucherStatus(`${data.message || "Áp dụng mã giảm giá thành công!"} (Giảm: ${formatVnd(discount)})`, "text-success fw-bold");
            discountDisplay.innerText = formatVnd(discount);
            totalDisplay.innerText = formatVnd(total);
            clearBtn.style.display = "inline-block";
            if (expectedDiscountInput) expectedDiscountInput.value = String(discount);
          }
        })
        .catch(() => {
          appliedVoucherCode = "";
          if (expectedDiscountInput) expectedDiscountInput.value = "";
          discountDisplay.innerText = "0 ₫";
          totalDisplay.innerText = formatVnd(initialSubtotal);
          setVoucherStatus("Không thể kiểm tra mã giảm giá lúc này.", "text-danger");
        })
        .finally(() => {
          applyBtn.disabled = false;
        });
    });

    clearBtn.addEventListener("click", function () {
      savePreference("NONE", null);
    });
  });
})();
