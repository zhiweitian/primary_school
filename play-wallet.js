(function (global) {
  const LS_KEY = "ps-play-wallet";
  const COST = 40;

  function round(n) {
    return Math.round(n * 4) / 4;
  }

  function load() {
    try {
      const s = JSON.parse(localStorage.getItem(LS_KEY));
      if (s && typeof s.balance === "number") return s;
    } catch (_) {}
    return { balance: 0 };
  }

  function save(s) {
    localStorage.setItem(LS_KEY, JSON.stringify(s));
    try {
      global.dispatchEvent(new CustomEvent("ps-wallet", { detail: s.balance }));
    } catch (_) {}
    const b = global.PrimarySchool;
    if (b && typeof b.onWallet === "function") {
      try { b.onWallet(JSON.stringify(s)); } catch (_) {}
    }
  }

  const PLAY_MS = 10 * 60 * 1000;
  const PLAY_LS = "ps-play-until";
  const STARTS_LS = "ps-play-starts";

  function normalizeStarts(list) {
    const all = (Array.isArray(list) ? list : []).map(Number).filter(t => t > 0).sort((x, y) => x - y);
    const out = [];
    all.forEach(t => {
      if (!out.length || t - out[out.length - 1] > 2000) out.push(t);
    });
    return out.slice(-200);
  }

  function readLocalStarts() {
    try {
      const a = JSON.parse(localStorage.getItem(STARTS_LS) || "[]");
      return Array.isArray(a) ? a : [];
    } catch (_) {
      return [];
    }
  }

  function writeLocalStarts(list) {
    try { localStorage.setItem(STARTS_LS, JSON.stringify(normalizeStarts(list))); } catch (_) {}
  }

  function loadStarts() {
    let a = readLocalStarts();
    try {
      if (global.PracticeStats && typeof global.PracticeStats.playStarts === "function") {
        a = a.concat(global.PracticeStats.playStarts());
      }
    } catch (_) {}
    try {
      if (global.PrimarySchool && typeof global.PrimarySchool.playStarts === "function") {
        const extra = JSON.parse(global.PrimarySchool.playStarts() || "[]");
        if (Array.isArray(extra)) a = a.concat(extra);
      }
    } catch (_) {}
    return normalizeStarts(a);
  }

  function logStart() {
    const t = Date.now();
    writeLocalStarts(readLocalStarts().concat(t));
    try {
      if (global.PracticeStats && typeof global.PracticeStats.logPlayStart === "function") {
        global.PracticeStats.logPlayStart(t);
      }
    } catch (_) {}
    try {
      const b = global.PrimarySchool;
      if (b && typeof b.logPlay === "function") b.logPlay(String(t));
    } catch (_) {}
  }

  function playUntil() {
    try { return Number(localStorage.getItem(PLAY_LS)) || 0; } catch (_) { return 0; }
  }

  function playLeftMs() {
    return Math.max(0, playUntil() - Date.now());
  }

  function emitPlay() {
    try { global.dispatchEvent(new Event("ps-play")); } catch (_) {}
  }

  const MEMORY = [
    "multiplication-table.html",
    "table-division.html",
    "mul-oral.html",
    "div-oral.html",
    "length-units.html",
    "length-convert.html",
    "length-mm-km.html",
    "mass-units.html",
    "area-units.html",
    "solid.html",
    "plane.html"
  ];
  function isMemory() {
    return !!global.WALLET_MEMORY || MEMORY.some(f => location.pathname.endsWith("/" + f));
  }

  const PlayWallet = {
    COST,
    PLAY_MS,
    get() {
      const b = load().balance;
      return typeof b === "number" && isFinite(b) ? b : 0;
    },
    add(delta) {
      const n = Number(delta);
      if (!isFinite(n) || n === 0) return this.get();
      const s = load();
      s.balance = round((s.balance || 0) + n);
      save(s);
      return s.balance;
    },
    spend(cost) {
      const need = Number(cost) || COST;
      const s = load();
      if ((s.balance || 0) + 1e-9 < need) return -1;
      s.balance = round((s.balance || 0) - need);
      save(s);
      return s.balance;
    },
    set(balance) {
      const n = Number(balance);
      const s = { balance: round(isFinite(n) ? n : 0) };
      save(s);
      return s.balance;
    },
    playLeftMs,
    isPlayActive() {
      return playLeftMs() > 0;
    },
    starts() {
      return loadStarts();
    },
    remember(extra) {
      if (!Array.isArray(extra) || !extra.length) return loadStarts();
      writeLocalStarts(readLocalStarts().concat(extra));
      try {
        if (global.PracticeStats && typeof global.PracticeStats.rememberPlayStarts === "function") {
          global.PracticeStats.rememberPlayStarts(extra);
        }
      } catch (_) {}
      return loadStarts();
    },
    tryPlay() {
      if (playLeftMs() > 0) return false;
      const n = this.spend(this.COST);
      if (n < 0) return false;
      logStart();
      try { localStorage.setItem(PLAY_LS, String(Date.now() + PLAY_MS)); } catch (_) {}
      emitPlay();
      const b = global.PrimarySchool;
      if (b && typeof b.startPlay === "function") {
        try { b.startPlay(); } catch (_) {}
      }
      return true;
    }
  };

  const EARN_LS = "ps-earn-log";
  const EARN_MAX = 5;

  function loadEarns() {
    try {
      const a = JSON.parse(localStorage.getItem(EARN_LS) || "[]");
      return Array.isArray(a) ? a : [];
    } catch (_) {
      return [];
    }
  }

  function practicePage() {
    return /\/apps\//.test(location.pathname) && !/\/apps\/dino\.html$/.test(location.pathname);
  }

  function practiceName() {
    return (document.title || "练习").replace(/[➗✖️]\s*/g, "").trim() || "练习";
  }

  let earnBase = null;

  function armEarn() {
    if (!practicePage()) return;
    earnBase = PlayWallet.get();
  }

  function flushEarn() {
    if (!practicePage() || earnBase == null) return;
    const delta = round(PlayWallet.get() - earnBase);
    earnBase = PlayWallet.get();
    if (!delta) return;
    const a = loadEarns();
    a.push({ name: practiceName(), delta: delta, at: Date.now() });
    try { localStorage.setItem(EARN_LS, JSON.stringify(a.slice(-EARN_MAX))); } catch (_) {}
  }

  PlayWallet.earns = loadEarns;
  armEarn();
  window.addEventListener("pagehide", flushEarn);
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "hidden") flushEarn();
  });

  global.PlayWallet = PlayWallet;

  const stats = global.PracticeStats;
  if (stats && typeof stats.create === "function") {
    const origCreate = stats.create;
    stats.create = function (id) {
      const p = origCreate(id);
      const origRecord = p.record.bind(p);
      p.record = function (correct) {
        const r = origRecord(correct);
        const d = global.WALLET_POINTS != null ? Number(global.WALLET_POINTS) : 1;
        if (!(d > 0)) return r;
        if (correct) PlayWallet.add(2 * d);
        else if (!isMemory()) PlayWallet.add(-d);
        return r;
      };
      return p;
    };
  }
})(window);
