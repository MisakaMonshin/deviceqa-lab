(() => {
  const SVG_NS = "http://www.w3.org/2000/svg";
  let selectedDeviceId = null;
  let timerId = null;

  const el = (id) => document.getElementById(id);

  function mk(tag, attrs = {}, text = null) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      node.setAttribute(k, v);
    }
    if (text !== null && text !== undefined) {
      node.textContent = String(text);
    }
    return node;
  }

  function svgEl(tag, attrs = {}, text = null) {
    const node = document.createElementNS(SVG_NS, tag);
    for (const [k, v] of Object.entries(attrs)) {
      node.setAttribute(k, String(v));
    }
    if (text !== null && text !== undefined) {
      node.textContent = String(text);
    }
    return node;
  }

  function fmtTime(iso) {
    if (!iso) return "-";
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return String(iso);
    return d.toLocaleString("zh-CN", { hour12: false });
  }

  function statusBadge(status) {
    const map = {
      ONLINE: ["ONLINE 在线", "badge badge-ok"],
      OFFLINE: ["OFFLINE 离线", "badge badge-crit"],
      NEVER_SEEN: ["NEVER_SEEN 未上报", "badge badge-muted"],
    };
    const [label, cls] = map[status] || [status, "badge badge-muted"];
    return mk("span", { class: cls }, label);
  }

  async function fetchJson(url, options) {
    const res = await fetch(url, options);
    const data = await res.json().catch(() => null);
    if (!res.ok) {
      const msg = data?.message || `HTTP ${res.status}`;
      throw new Error(msg);
    }
    if (!data || typeof data !== "object") throw new Error("无效 JSON 响应");
    return data;
  }

  async function loadHealth() {
    const badge = el("healthBadge");
    try {
      const data = await fetchJson("/api/v1/health");
      if (data.status !== "UP" || data.database !== "UP") throw new Error("健康检查未通过");
      badge.className = "badge badge-ok";
      badge.textContent = `后端与库 UP (${data.dbProduct || "DB"})`;
    } catch (e) {
      badge.className = "badge badge-crit";
      badge.textContent = `服务异常: ${e.message}`;
    }
  }

  async function loadDevices() {
    const grid = el("deviceGrid");
    try {
      const devices = await fetchJson("/api/v1/devices");
      el("kpiTotal").textContent = String(devices.length);
      const online = devices.filter((d) => d.status === "ONLINE").length;
      const offline = devices.filter((d) => d.status === "OFFLINE").length;
      el("kpiOnline").textContent = `${online} / ${offline}`;

      grid.replaceChildren();
      if (!devices.length) {
        selectedDeviceId = null;
        loadTrend(null);
        grid.appendChild(mk("div", { class: "empty" }, "暂无已注册设备，请先运行 sql/02_seed_demo.sql 或模拟设备脚本"));
        return;
      }

      if (!selectedDeviceId || !devices.some((d) => d.deviceId === selectedDeviceId)) {
        selectedDeviceId = devices[0].deviceId;
      }

      for (const d of devices) {
        const card = mk("div", {
          class: `device-card${d.deviceId === selectedDeviceId ? " selected" : ""}`,
        });
        card.addEventListener("click", () => {
          selectedDeviceId = d.deviceId;
          loadDevices();
          loadTrend(null);
        });

        const top = mk("div", { class: "device-top" });
        top.appendChild(mk("span", { class: "device-id" }, d.deviceId));
        top.appendChild(statusBadge(d.status));
        card.appendChild(top);

        card.appendChild(mk("div", { class: "device-name" }, `${d.deviceName} · ${d.sourceType}`));

        const metrics = mk("div", { class: "device-metrics" });
        const tempTxt = d.latestRawStatus === "OK" && Number.isFinite(d.latestTemperatureC)
          ? `${Number(d.latestTemperatureC).toFixed(2)} °C` : "-";
        const humTxt = d.latestRawStatus === "OK" && Number.isFinite(d.latestHumidityPct)
          ? `${Number(d.latestHumidityPct).toFixed(2)} %RH` : "-";
        metrics.appendChild(mk("span", {}, `温度: ${tempTxt}`));
        metrics.appendChild(mk("span", {}, `湿度: ${humTxt}`));
        card.appendChild(metrics);

        card.appendChild(mk(
          "div",
          { class: "device-meta" },
          `阈值 ${d.tempMin}~${d.tempMax}°C / ${d.humMin}~${d.humMax}% · 心跳 ${d.heartbeatTimeoutSec}s · 最近: ${fmtTime(d.lastSeenAt)}`
        ));
        grid.appendChild(card);
      }

      await loadTrend(selectedDeviceId);
    } catch (e) {
      selectedDeviceId = null;
      loadTrend(null);
      el("kpiTotal").textContent = el("kpiOnline").textContent = "-";
      grid.replaceChildren(mk("div", { class: "empty" }, `加载设备失败：${e.message}`));
    }
  }

  async function loadTrend(deviceId) {
    el("selectedDeviceLabel").textContent = deviceId || "-";
    const wrap = el("trendContainer");
    if (!deviceId) {
      wrap.replaceChildren(mk("div", { class: "empty" }, "请选择设备"));
      return;
    }
    try {
      const rows = await fetchJson(`/api/v1/devices/${encodeURIComponent(deviceId)}/telemetry?limit=40`);
      if (deviceId !== selectedDeviceId) return;
      const valid = rows
        .filter((r) => r.rawStatus === "OK" && Number.isFinite(r.temperatureC) && Number.isFinite(r.humidityPct))
        .reverse();
      if (!valid.length) {
        wrap.replaceChildren(mk("div", { class: "empty" }, "该设备暂无有效温湿度记录"));
        return;
      }

      const w = 640, h = 230, padL = 42, padR = 42, padT = 18, padB = 28;
      const svg = svgEl("svg", { viewBox: `0 0 ${w} ${h}`, role: "img", "aria-label": "温湿度趋势图" });

      const temps = valid.map((r) => Number(r.temperatureC));
      const hums = valid.map((r) => Number(r.humidityPct));
      const tMin = Math.floor(Math.min(...temps, 10) - 2);
      const tMax = Math.ceil(Math.max(...temps, 35) + 2);
      const hMin = 0, hMax = 100;

      const xAt = (i) => valid.length === 1 ? (padL + w - padR) / 2 : padL + (i / (valid.length - 1)) * (w - padL - padR);
      const yTemp = (v) => padT + (1 - (v - tMin) / Math.max(1, tMax - tMin)) * (h - padT - padB);
      const yHum = (v) => padT + (1 - (v - hMin) / (hMax - hMin)) * (h - padT - padB);

      for (let k = 0; k <= 4; k++) {
        const y = padT + (k / 4) * (h - padT - padB);
        svg.appendChild(svgEl("line", { x1: padL, y1: y, x2: w - padR, y2: y, stroke: "#e2e8f0", "stroke-width": 1 }));
        const tv = (tMax - (k / 4) * (tMax - tMin)).toFixed(0);
        const hv = (hMax - (k / 4) * (hMax - hMin)).toFixed(0);
        svg.appendChild(svgEl("text", { x: padL - 6, y: y + 4, "text-anchor": "end", fill: "#dc2626", "font-size": 10 }, `${tv}°`));
        svg.appendChild(svgEl("text", { x: w - padR + 6, y: y + 4, "text-anchor": "start", fill: "#0284c7", "font-size": 10 }, `${hv}%`));
      }

      const tPts = valid.map((r, i) => `${xAt(i).toFixed(1)},${yTemp(Number(r.temperatureC)).toFixed(1)}`).join(" ");
      const hPts = valid.map((r, i) => `${xAt(i).toFixed(1)},${yHum(Number(r.humidityPct)).toFixed(1)}`).join(" ");
      svg.appendChild(svgEl("polyline", { fill: "none", stroke: "#dc2626", "stroke-width": 2.2, points: tPts }));
      svg.appendChild(svgEl("polyline", { fill: "none", stroke: "#0284c7", "stroke-width": 2.2, "stroke-dasharray": "5,3", points: hPts }));

      valid.forEach((r, i) => {
        svg.appendChild(svgEl("circle", { cx: xAt(i), cy: yTemp(Number(r.temperatureC)), r: 2.6, fill: "#dc2626" }));
        svg.appendChild(svgEl("circle", { cx: xAt(i), cy: yHum(Number(r.humidityPct)), r: 2.4, fill: "#0284c7" }));
      });

      svg.appendChild(svgEl("text", { x: padL, y: h - 8, fill: "#64748b", "font-size": 10 }, `#${valid[0].seqNo}`));
      svg.appendChild(svgEl("text", { x: w - padR, y: h - 8, "text-anchor": "end", fill: "#64748b", "font-size": 10 }, `#${valid[valid.length - 1].seqNo}`));

      wrap.replaceChildren(svg);
    } catch (e) {
      if (deviceId !== selectedDeviceId) return;
      wrap.replaceChildren(mk("div", { class: "empty" }, `加载趋势失败：${e.message}`));
    }
  }

  async function loadAlerts() {
    const body = el("alertBody");
    const statusFilter = el("alertFilter").value;
    try {
      const openAll = await fetchJson("/api/v1/alerts?status=OPEN&limit=500");
      if (!Array.isArray(openAll)) throw new Error("告警统计格式错误");
      el("kpiAlerts").textContent = openAll.length === 500 ? "500+" : String(openAll.length);

      const url = statusFilter
        ? `/api/v1/alerts?status=${encodeURIComponent(statusFilter)}&limit=100`
        : "/api/v1/alerts?limit=100";
      const rows = await fetchJson(url);
      if (!Array.isArray(rows)) throw new Error("告警列表格式错误");
      body.replaceChildren();
      if (!rows.length) {
        const tr = mk("tr");
        const td = mk("td", { colspan: "10", class: "empty" }, "当前无匹配告警记录");
        tr.appendChild(td);
        body.appendChild(tr);
        return;
      }

      for (const a of rows) {
        const tr = mk("tr");
        tr.appendChild(mk("td", {}, a.id));
        tr.appendChild(mk("td", {}, a.deviceId));
        tr.appendChild(mk("td", {}, a.sourceType));
        tr.appendChild(mk("td", {}, a.alertType));
        const sevTd = mk("td");
        sevTd.appendChild(mk("span", {
          class: a.severity === "CRITICAL" ? "badge badge-crit" : "badge badge-warn",
        }, a.severity));
        tr.appendChild(sevTd);
        const mv = a.measuredValue ?? "-";
        const tv = a.thresholdValue ?? "-";
        tr.appendChild(mk("td", {}, `${mv} / ${tv}`));
        tr.appendChild(mk("td", {}, a.message));
        const stTd = mk("td");
        stTd.appendChild(mk("span", {
          class: a.status === "OPEN" ? "badge badge-crit" : "badge badge-ok",
        }, a.status));
        tr.appendChild(stTd);
        tr.appendChild(mk("td", {}, fmtTime(a.createdAt)));
        const actTd = mk("td");
        if (a.status === "OPEN") {
          const btn = mk("button", { type: "button", class: "btn-ack" }, "确认 ACK");
          btn.addEventListener("click", async () => {
            await fetchJson(`/api/v1/alerts/${a.id}/ack`, { method: "POST" });
            await loadAlerts();
            await loadDevices();
          });
          actTd.appendChild(btn);
        } else {
          actTd.textContent = "已处理";
        }
        tr.appendChild(actTd);
        body.appendChild(tr);
      }
    } catch (e) {
      el("kpiAlerts").textContent = "-";
      const tr = mk("tr");
      tr.appendChild(mk("td", { colspan: "10", class: "empty" }, `加载告警失败：${e.message}`));
      body.replaceChildren(tr);
    }
  }

  async function loadQaReport() {
    const box = el("qaReportBox");
    const hwBadge = el("hwBadge");
    try {
      const data = await fetchJson("/api/v1/qa/latest-report");
      hwBadge.className = data.hardwareConnected === true ? "badge badge-ok" : "badge badge-muted";
      hwBadge.textContent = data.hardwareConnected === true
        ? "HARDWARE_ESP32S3 已接入"
        : "HARDWARE_ESP32S3 待到货";

      if (!data.available) {
        el("kpiQa").textContent = "待运行";
        box.replaceChildren(mk("div", { class: "empty" }, data.message || "暂无报告"));
        return;
      }

      const s = data.summary || {};
      const junit = s.junit || {};
      const py = s.pytest || {};
      for (const suite of [junit, py]) {
        if (typeof suite.executed !== "boolean" ||
            ![suite.total, suite.passed, suite.failed, suite.skipped].every(n => Number.isSafeInteger(n) && n >= 0) ||
            suite.total !== suite.passed + suite.failed + suite.skipped) throw new Error("报告统计无效");
      }
      const score = x => x.executed ? `${x.passed}/${x.total}` : "未执行";
      el("kpiQa").textContent = `JUnit ${score(junit)} · pytest ${score(py)}`;

      const rows = [
        ["生成时间", fmtTime(s.generated_at)],
        ["JUnit 5 单元/契约", !junit.executed ? "未执行" : `${junit.passed ?? 0} 通过 / ${junit.failed ?? 0} 失败 / ${junit.skipped ?? 0} 跳过`],
        ["pytest", py.executed ? `${py.passed ?? 0} 通过 / ${py.failed ?? 0} 失败 / ${py.skipped ?? 0} 跳过` : `未执行（${py.reason || "待连库"}）`],
        ["实库测试", py.reason || "详见 pytest 明细"],
        ["硬件真机验证", s.hardware_verified === true ? "已验证" : "未验证（ESP32-S3 未到货）"],
        ["环境", s.environment || "-"],
      ];
      box.replaceChildren();
      for (const [k, v] of rows) {
        const line = mk("div", { class: "report-kv" });
        line.appendChild(mk("span", { class: "muted" }, k));
        line.appendChild(mk("strong", {}, v));
        box.appendChild(line);
      }
    } catch (e) {
      el("kpiQa").textContent = "读取失败";
      box.replaceChildren(mk("div", { class: "empty" }, e.message));
    }
  }

  async function refreshAll() {
    await Promise.all([loadHealth(), loadDevices(), loadAlerts(), loadQaReport()]);
  }

  function syncTimer() {
    if (timerId) {
      clearInterval(timerId);
      timerId = null;
    }
    if (el("autoRefresh").checked) {
      timerId = setInterval(refreshAll, 5000);
    }
  }

  el("refreshBtn").addEventListener("click", refreshAll);
  el("alertFilter").addEventListener("change", loadAlerts);
  el("autoRefresh").addEventListener("change", syncTimer);

  refreshAll();
  syncTimer();
})();
