const $ = (id) => document.getElementById(id);

let appState = null;
let sortMode = "ping";
let selectedPreset = 50000;
let tgPollTimer = null;
let tgBotUrl = "";
let trialPollCounter = 0;

function showToast(msg) {
  const el = $("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(showToast._t);
  showToast._t = setTimeout(() => el.classList.add("hidden"), 4000);
}

async function api(method, path, body = null) {
  const opts = { method, headers: { "Content-Type": "application/json" } };
  if (body !== null) opts.body = JSON.stringify(body);
  const r = await fetch(path, opts);
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || `خطای سرور (${r.status})`);
  return data;
}

function fmtBytes(b) {
  if (!b || b <= 0) return "0 GB";
  return (b / (1024 ** 3)).toFixed(2) + " GB";
}

function fmtDuration(ms) {
  if (!ms || ms <= 0) return "00:00:00";
  const sec = Math.floor(ms / 1000);
  const h = String(Math.floor(sec / 3600)).padStart(2, "0");
  const m = String(Math.floor((sec % 3600) / 60)).padStart(2, "0");
  const s = String(sec % 60).padStart(2, "0");
  return `${h}:${m}:${s}`;
}

function renderState(st) {
  appState = st;
  const light = st.settings?.theme === "light";
  document.body.classList.toggle("theme-light", light);
  $("chk-light").checked = light;
  $("chk-sysproxy").checked = st.settings?.system_proxy_enabled !== false;
  $("chk-iranbypass").checked = st.settings?.iran_bypass_enabled !== false;
  $("inp-api-url").value = st.settings?.api_base_url || "https://tarazyar.top";
  $("inp-bs-key").value = st.settings?.bootstrap_key_hex || "";
  $("sidebar-version").textContent = "v" + (st.app_version || "2.3.0");

  if (!st.authenticated) {
    $("login-view").classList.remove("hidden");
    $("app-view").classList.add("hidden");
    return;
  }

  $("login-view").classList.add("hidden");
  $("app-view").classList.remove("hidden");
  $("sidebar-user").textContent = st.account?.username || "کاربر V2Fin";

  // VPN Status
  const vpn = st.vpn || {};
  const badge = $("conn-badge");
  const power = $("btn-power");
  if (vpn.connected) {
    badge.textContent = "متصل";
    badge.className = "status-pill connected";
    power.classList.add("connected");
    $("power-label").textContent = "قطع اتصال";
  } else if (vpn.connecting) {
    badge.textContent = "در حال اتصال...";
    badge.className = "status-pill connecting";
    power.classList.remove("connected");
    $("power-label").textContent = "لطفاً صبر کنید";
  } else {
    badge.textContent = "قطع";
    badge.className = "status-pill disconnected";
    power.classList.remove("connected");
    $("power-label").textContent = "اتصال";
  }

  $("active-server-line").textContent = vpn.active_tag
    ? `سرور فعال: ${vpn.active_tag}`
    : "سرور انتخابی: خودکار (هوشمند)";
  $("proxy-note").textContent = vpn.proxy_note || "";
  $("sb-status-text").textContent = vpn.singbox_installed ? "نصب‌شده ✅" : "نیاز به دانلود ⚠️";
  $("settings-sb-path").textContent = vpn.singbox_path || "پیدا نشد — روی دانلود خودکار بزنید";
  $("ports-text").textContent = `SOCKS ${vpn.socks_port || 10808} · HTTP ${vpn.mixed_port || 10809}`;
  $("configs-count-text").textContent = String((st.configs || []).length);

  if (vpn.last_error) {
    $("vpn-error").textContent = vpn.last_error;
    $("vpn-error").classList.remove("hidden");
  } else {
    $("vpn-error").classList.add("hidden");
  }

  // Usage
  const acc = st.account || {};
  if (acc.is_unlimited) {
    $("usage-text").textContent = `${fmtBytes(acc.used_bytes)} / نامحدود`;
    $("usage-bar").style.width = "10%";
  } else if (acc.total_bytes > 0) {
    $("usage-text").textContent = `${fmtBytes(acc.used_bytes)} از ${fmtBytes(acc.total_bytes)}`;
    const pct = Math.min(100, Math.round((acc.used_bytes / acc.total_bytes) * 100));
    $("usage-bar").style.width = `${pct}%`;
  } else {
    $("usage-text").textContent = fmtBytes(acc.used_bytes);
    $("usage-bar").style.width = "0%";
  }
  $("expiry-text").textContent = acc.expiry_epoch_ms > 0
    ? new Date(acc.expiry_epoch_ms).toLocaleDateString("fa-IR")
    : "نامشخص";

  renderConfigs(st.configs || [], vpn.active_tag || "");
  updateTrialBanner();
}

function renderConfigs(configs, activeTag) {
  const list = $("configs-list");
  list.innerHTML = "";
  const sorted = [...configs].sort((a, b) => {
    if (sortMode === "ping") {
      const pa = a.latency_ms > 0 ? a.latency_ms : 999999;
      const pb = b.latency_ms > 0 ? b.latency_ms : 999999;
      return pa - pb;
    }
    return (a.tag || "").localeCompare(b.tag || "");
  });
  if (!sorted.length) {
    list.innerHTML = `<div class="card hint-text">هنوز سروری همگام‌سازی نشده است. روی «همگام‌سازی» بزنید.</div>`;
    return;
  }
  for (const cfg of sorted) {
    const row = document.createElement("div");
    row.className = "config-row" + (cfg.tag === activeTag ? " active" : "");
    const pingText = cfg.latency_ms > 0 ? `${cfg.latency_ms} ms` : (cfg.latency_ms === -1 ? "خطا" : "—");
    const pingCls = cfg.latency_ms > 0 ? "good" : (cfg.latency_ms === -1 ? "bad" : "");
    row.innerHTML = `
      <div>
        <div style="font-weight:700;">${cfg.tag}</div>
        <div class="hint-text ltr" style="margin:0;">${cfg.protocol.toUpperCase()} · ${cfg.server}:${cfg.port}</div>
      </div>
      <span class="ping-badge ${pingCls}">${pingText}</span>
    `;
    row.onclick = async () => {
      try {
        const next = await api("POST", "/local/vpn/select", { tag: cfg.tag });
        renderState(next);
        showToast(`سرور «${cfg.tag}» انتخاب شد.`);
      } catch (e) { showToast(e.message); }
    };
    list.appendChild(row);
  }
}

async function loadWallet() {
  try {
    const data = await api("GET", "/local/wallet");
    const bal = data.wallet?.balance_toman ?? Math.floor((data.wallet?.balance_irr || 0) / 10);
    $("wallet-balance").textContent = `${Number(bal).toLocaleString("en-US")} تومان`;

    const card = data.card_info;
    if (card && card.configured && card.card_number) {
      $("card-box").classList.remove("hidden");
      $("card-number").textContent = card.card_number.replace(/\D/g, "").replace(/(.{4})/g, "$1 - ").replace(/ - $/, "");
      $("card-holder").textContent = `${card.card_bank} · ${card.card_holder}`;
      $("btn-copy-card").onclick = () => {
        navigator.clipboard?.writeText(card.card_number);
        showToast("شماره کارت کپی شد.");
      };
    }

    const presets = (card?.preset_amounts_toman?.length ? card.preset_amounts_toman : [50000, 90000, 120000, 185000, 250000, 500000]);
    const wrap = $("preset-amounts");
    wrap.innerHTML = "";
    for (const amt of presets) {
      const btn = document.createElement("button");
      btn.className = "chip" + (selectedPreset === amt ? " active" : "");
      btn.textContent = `${amt.toLocaleString("en-US")} T`;
      btn.onclick = () => {
        selectedPreset = amt;
        $("inp-custom-amount").value = "";
        loadWallet();
      };
      wrap.appendChild(btn);
    }

    const plansWrap = $("rial-plans-list");
    plansWrap.innerHTML = "";
    for (const p of (data.rial_plans || [])) {
      const cardEl = document.createElement("div");
      cardEl.className = "plan-card";
      cardEl.innerHTML = `
        <div>
          <div class="plan-title">${p.name_fa || p.name_en}</div>
          <div class="hint-text">${p.is_unlimited ? "حجم نامحدود" : `${p.quota_gb} گیگابایت`} · ${p.days} روزه</div>
        </div>
        <div class="row between">
          <div class="plan-price">${Number(p.price_toman).toLocaleString("en-US")} تومان</div>
          <button class="btn btn-primary sm">خرید بسته</button>
        </div>
      `;
      cardEl.querySelector("button").onclick = async () => {
        if (!confirm(`آیا از خرید بسته «${p.name_fa}» به مبلغ ${Number(p.price_toman).toLocaleString("en-US")} تومان از کیف‌پول مطمئن هستید؟`)) return;
        try {
          const res = await api("POST", "/local/wallet/purchase-rial", { plan_code: p.code });
          showToast(`بسته ${res.name_fa} فعال شد! موجودی جدید: ${Number(res.balance_toman).toLocaleString("en-US")} تومان`);
          await loadWallet();
          renderState(await api("POST", "/local/sync"));
        } catch (e) {
          showToast(e.message);
          if (e.message.includes("کافی نیست")) {
            selectedPreset = 0;
            $("inp-custom-amount").value = String(p.price_toman);
          }
        }
      };
      plansWrap.appendChild(cardEl);
    }
  } catch (e) {
    showToast(e.message);
  }
}

function updateTrialBanner() {
  const deadline = appState?.trial_verify_deadline_ms || 0;
  const botUrl = appState?.trial_bot_url || "";
  const remSec = Math.max(0, Math.floor((deadline - Date.now()) / 1000));
  if (deadline > 0 && botUrl && remSec > 0) {
    const mm = String(Math.floor(remSec / 60)).padStart(2, "0");
    const ss = String(remSec % 60).padStart(2, "0");
    $("trial-banner-title").textContent = `تایید تست رایگان تا ${mm}:${ss} دیگر`;
    $("trial-banner").classList.remove("hidden");
  } else {
    $("trial-banner").classList.add("hidden");
  }
}

// Navigation
document.querySelectorAll(".nav-item").forEach((btn) => {
  btn.onclick = () => {
    document.querySelectorAll(".nav-item").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".tab-panel").forEach((p) => p.classList.remove("active"));
    btn.classList.add("active");
    $("tab-" + btn.dataset.tab).classList.add("active");
    if (btn.dataset.tab === "wallet") loadWallet();
  };
});

// Auth handlers
$("btn-login").onclick = async () => {
  $("login-error").classList.add("hidden");
  $("btn-login").disabled = true;
  try {
    const st = await api("POST", "/local/auth/login", {
      username: $("inp-user").value,
      password: $("inp-pass").value,
    });
    renderState(st);
    showToast("ورود با موفقیت انجام شد.");
  } catch (e) {
    $("login-error").textContent = e.message;
    $("login-error").classList.remove("hidden");
  } finally {
    $("btn-login").disabled = false;
  }
};

$("btn-trial-start").onclick = async () => {
  $("login-error").classList.add("hidden");
  $("btn-trial-start").disabled = true;
  try {
    const st = await api("POST", "/local/auth/trial/start");
    renderState(st);
    showToast("تست رایگان ۱ روزه (۵۰۰ مگابایت) فعال شد! تا ۵ دقیقه آینده شماره خود را در تلگرام تایید کنید.");
  } catch (e) {
    $("login-error").textContent = e.message;
    $("login-error").classList.remove("hidden");
  } finally {
    $("btn-trial-start").disabled = false;
  }
};

$("btn-tg-login").onclick = async () => {
  $("login-error").classList.add("hidden");
  try {
    const init = await api("POST", "/local/auth/telegram/init");
    tgBotUrl = init.bot_url || "";
    $("login-form-area").classList.add("hidden");
    $("tg-pending-area").classList.remove("hidden");
    clearInterval(tgPollTimer);
    tgPollTimer = setInterval(async () => {
      try {
        const poll = await api("POST", "/local/auth/telegram/poll", { nonce: init.nonce });
        if (poll.status === "approved") {
          clearInterval(tgPollTimer);
          $("tg-pending-area").classList.add("hidden");
          $("login-form-area").classList.remove("hidden");
          renderState(await api("GET", "/local/state"));
          showToast("ورود با تلگرام موفق بود!");
        } else if (poll.status === "expired") {
          clearInterval(tgPollTimer);
          $("tg-pending-area").classList.add("hidden");
          $("login-form-area").classList.remove("hidden");
          $("login-error").textContent = "زمان تایید تلگرام به پایان رسید.";
          $("login-error").classList.remove("hidden");
        }
      } catch (_) {}
    }, 2000);
  } catch (e) {
    $("login-error").textContent = e.message;
    $("login-error").classList.remove("hidden");
  }
};

$("btn-tg-reopen").onclick = () => tgBotUrl && api("POST", "/local/open-url", { url: tgBotUrl });
$("btn-tg-cancel").onclick = () => {
  clearInterval(tgPollTimer);
  $("tg-pending-area").classList.add("hidden");
  $("login-form-area").classList.remove("hidden");
};
$("btn-trial-verify").onclick = () => appState?.trial_bot_url && api("POST", "/local/open-url", { url: appState.trial_bot_url });
$("btn-logout").onclick = async () => renderState(await api("POST", "/local/auth/logout"));

// VPN controls
$("btn-power").onclick = async () => {
  $("btn-power").disabled = true;
  try {
    const endpoint = appState?.vpn?.connected ? "/local/vpn/disconnect" : "/local/vpn/connect";
    const st = await api("POST", endpoint, {});
    renderState(st);
  } catch (e) {
    showToast(e.message);
    renderState(await api("GET", "/local/state"));
  } finally {
    $("btn-power").disabled = false;
  }
};

$("btn-connect-fastest").onclick = async () => {
  const btn = $("btn-connect-fastest");
  const prevText = btn.textContent;
  btn.disabled = true;
  $("btn-power").disabled = true;
  btn.textContent = "⏳ در حال تست دقیق همه کانفیگ‌ها...";
  try {
    const res = await api("POST", "/local/vpn/connect-fastest", {});
    if (res.state) renderState(res.state);
    showToast(`متصل به سریع‌ترین سرور: ${res.best_tag} (${res.best_latency_ms} ms) — ${res.alive_count} از ${res.tested_count} سرور سالم`);
  } catch (e) {
    showToast(e.message);
    try { renderState(await api("GET", "/local/state")); } catch (_) {}
  } finally {
    btn.disabled = false;
    $("btn-power").disabled = false;
    btn.textContent = prevText;
  }
};

$("btn-ping-all").onclick = async () => {
  $("btn-ping-all").disabled = true;
  try {
    const res = await api("POST", "/local/vpn/ping");
    if (res.state) renderState(res.state);
    showToast("تست پینگ سرورها انجام شد.");
  } catch (e) { showToast(e.message); }
  finally { $("btn-ping-all").disabled = false; }
};

$("sort-ping").onclick = () => {
  sortMode = "ping";
  $("sort-ping").classList.add("active");
  $("sort-name").classList.remove("active");
  renderConfigs(appState?.configs || [], appState?.vpn?.active_tag || "");
};
$("sort-name").onclick = () => {
  sortMode = "name";
  $("sort-name").classList.add("active");
  $("sort-ping").classList.remove("active");
  renderConfigs(appState?.configs || [], appState?.vpn?.active_tag || "");
};

async function runSync(feedbackEl = null) {
  try {
    const st = await api("POST", "/local/sync");
    renderState(st);
    const msg = `همگام‌سازی موفق (${(st.configs || []).length} سرور دریافت شد).`;
    showToast(msg);
    if (feedbackEl) {
      feedbackEl.className = "alert alert-ok";
      feedbackEl.textContent = msg;
    }
  } catch (e) {
    showToast(e.message);
    if (feedbackEl) {
      feedbackEl.className = "alert alert-error";
      feedbackEl.textContent = e.message;
    }
  }
}
$("btn-sync-top").onclick = () => runSync();
$("btn-sync-settings").onclick = () => runSync($("sync-feedback"));

// Receipt upload
$("btn-submit-receipt").onclick = async () => {
  const customVal = parseInt($("inp-custom-amount").value || "0", 10);
  const amountToman = customVal > 0 ? customVal : selectedPreset;
  const file = $("inp-receipt-file").files[0];
  const fb = $("receipt-feedback");
  if (!amountToman || amountToman < 10000) {
    fb.className = "alert alert-error";
    fb.textContent = "لطفاً مبلغ معتبری انتخاب یا وارد کنید.";
    return;
  }
  $("btn-submit-receipt").disabled = true;
  try {
    let imgB64 = "";
    let filename = "receipt.jpg";
    if (file) {
      filename = file.name;
      imgB64 = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(String(reader.result).split(",")[1] || "");
        reader.onerror = reject;
        reader.readAsDataURL(file);
      });
    }
    const res = await api("POST", "/local/wallet/receipt", {
      amount_toman: amountToman,
      tracking_code: $("inp-tracking").value,
      image_base64: imgB64,
      filename,
    });
    fb.className = "alert alert-ok";
    fb.textContent = res.ocr_summary || "رسید با موفقیت ثبت شد و برای تایید نهایی به ادمین ارسال گردید.";
    $("inp-receipt-file").value = "";
  } catch (e) {
    fb.className = "alert alert-error";
    fb.textContent = e.message;
  } finally {
    $("btn-submit-receipt").disabled = false;
  }
};
$("btn-wallet-refresh").onclick = loadWallet;

// Settings
$("btn-download-sb").onclick = async () => {
  $("btn-download-sb").disabled = true;
  showToast("در حال دانلود هسته sing-box برای سیستم شما...");
  try {
    const res = await api("POST", "/local/singbox/download");
    renderState(res.state);
    showToast("هسته sing-box با موفقیت نصب شد!");
  } catch (e) {
    showToast(e.message);
  } finally {
    $("btn-download-sb").disabled = false;
  }
};

$("btn-save-settings").onclick = async () => {
  const st = await api("POST", "/local/settings", {
    system_proxy_enabled: $("chk-sysproxy").checked,
    iran_bypass_enabled: $("chk-iranbypass").checked,
    theme: $("chk-light").checked ? "light" : "dark",
    api_base_url: $("inp-api-url").value.trim() || "https://tarazyar.top",
    bootstrap_key_hex: $("inp-bs-key").value.trim(),
  });
  renderState(st);
  showToast("تنظیمات ذخیره شد.");
};

// Live 1s timer + 3s trial status polling
setInterval(async () => {
  if (!appState) return;
  if (appState.vpn?.connected && appState.vpn?.connected_at_ms > 0) {
    $("conn-timer").textContent = fmtDuration(Date.now() - appState.vpn.connected_at_ms);
  } else {
    $("conn-timer").textContent = "00:00:00";
  }
  updateTrialBanner();
  if (appState.authenticated && appState.trial_verify_deadline_ms > 0) {
    trialPollCounter += 1;
    if (trialPollCounter % 3 === 0) {
      try {
        const res = await api("GET", "/local/trial/status");
        if (res.status && res.status !== "pending_verify") {
          if (res.message_fa) showToast(res.message_fa);
          renderState(await api("GET", "/local/state"));
        }
      } catch (_) {}
    }
  }
}, 1000);

// Initial boot
api("GET", "/local/state").then(renderState).catch((e) => showToast(e.message));
