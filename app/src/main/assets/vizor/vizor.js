/* VIZOR · 景兆管家 2.8 — Android Cockpit Controller
 * 与桌面 vizor-hermes-suite 的 WebGL2 核心（core.html?embed=1）通过 vizor-silk 协议联动。 */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var core = $('core');
  var settings = {};
  var grade = 'obsidian';
  var coreOn = true;
  var grades = ['obsidian', 'paper', 'dim'];
  var forms = ['mobius', 'halo', 'crown', 'infinity'];
  var formIdx = 0;
  var t0 = Date.now();
  var meta = { tps: 0, ttft: 0, tokens: 0, tools: 0 };
  var busy = false;
  var voiceActive = false;
  var muted = false;
  var currentReply = null;
  var selectedText = '';
  var palIdx = 0;
  var upStart = Date.now();

  /* ---------- 原生桥 ---------- */
  function call(name, arg) {
    try {
      if (window.VizorBridge && typeof window.VizorBridge[name] === 'function') {
        return arg === undefined ? window.VizorBridge[name]() : window.VizorBridge[name](arg);
      }
    } catch (e) { console.warn('bridge', name, e); }
    return null;
  }
  function toast(msg) {
    var el = $('toast');
    el.textContent = msg;
    el.classList.add('on');
    clearTimeout(toast._t);
    toast._t = setTimeout(function () { el.classList.remove('on'); }, 2100);
  }

  /* ---------- 核心信号桥 ---------- */
  function coreSend(obj) {
    try {
      if (core.contentWindow) core.contentWindow.postMessage(Object.assign({ type: 'vizor-silk' }, obj), '*');
    } catch (e) {}
  }
  function syncCore(extra) {
    var base = {
      grade: grade === 'paper' ? 'paper' : 'obsidian',
      hud: !busy,
      tokenRate: Math.min(1, meta.tps / 45),
      tps: meta.tps,
      ctx: { used: Math.min(.96, .14 + meta.tokens / 4200), src: 'live' },
      toolStats: { n: meta.tools, failed: 0 }
    };
    coreSend(Object.assign(base, extra || {}));
  }
  function bootCore() {
    syncCore({ state: 'idle', standby: forms[formIdx] });
    var L = $('flanks').classList.contains('open');
    coreSend({ safe: L ? [Math.round(innerWidth * .24), 90, Math.round(innerWidth * .76), innerHeight - 150]
                       : [0, 84, innerWidth, innerHeight - 150] });
  }
  core.addEventListener('load', function () {
    bootCore();
    setTimeout(bootCore, 180);
    setTimeout(bootCore, 650);
  });
  window.addEventListener('message', function (e) {
    if (e.data && e.data.type === 'vizor-silk-out' && currentReply) {
      // 光带锚点：核心向正在生成的文字发脉冲
      if (Math.random() < .35) coreSend({ tetherPulse: true });
    }
  });

  /* ---------- 色阶 / 顶栏 / 安全区 ---------- */
  function applyGrade(g, save) {
    grade = g;
    document.documentElement.setAttribute('data-grade', g);
    var label = g.toUpperCase();
    $('grade-label').textContent = label;
    $('grade-short').textContent = label;
    $('uplink-grade').textContent = label;
    syncCore({ grade: g === 'paper' ? 'paper' : 'obsidian', impulse: true });
    log('GRADE LOCKED · ' + label, true);
    if (save) { call('coreSignal', JSON.stringify({ grade: g })); }
  }
  function setCore(on) {
    coreOn = on;
    core.classList.toggle('off', !on);
    $('core-label').textContent = on ? 'ON' : 'OFF';
    syncCore({ paused: !on });
    call('coreSignal', JSON.stringify({ coreOn: on }));
  }
  function setForm(idx) {
    formIdx = (idx + forms.length) % forms.length;
    var f = forms[formIdx];
    $('form-label').textContent = f.toUpperCase();
    coreSend({ standby: f, state: f === 'mobius' ? 'idle' : f, impulse: true });
    log('TOPOLOGY · ' + f.toUpperCase(), true);
  }
  function clockTick() {
    var d = new Date(), p = function (n) { return String(n).padStart(2, '0'); };
    var hm = p(d.getHours()) + ':' + p(d.getMinutes());
    $('clock').textContent = hm;
    $('dor-clock').textContent = '|' + hm + '|';
    $('dor-date').textContent = d.getFullYear() + '.' + p(d.getMonth() + 1) + '.' + p(d.getDate()) +
      ' · ' + (grade === 'paper' ? 'PAPER' : grade === 'dim' ? 'DIM' : 'OBSIDIAN') + ' · STANDBY';
    var up = Math.floor((Date.now() - t0) / 1000);
    $('kpi-up').textContent = p(Math.floor(up / 60)) + ':' + p(up % 60);
  }
  function setupSafeArea() {
    var sat = Number(call('getStatusBarHeight')) || 0;
    document.documentElement.style.setProperty('--sat', Math.max(sat, 8) + 'px');
    document.documentElement.style.setProperty('--sab', '8px');
  }

  /* ---------- 内核日志 ---------- */
  function log(msg, red) {
    var box = $('kernel-log'), d = document.createElement('div');
    var p = function (n) { return String(n).padStart(2, '0'); };
    var now = new Date();
    d.innerHTML = '<b>' + p(now.getHours()) + ':' + p(now.getMinutes()) + ':' + p(now.getSeconds()) + '</b>' +
      '<span class="t">' + esc(msg.toUpperCase()) + '</span>';
    if (red) d.style.color = 'var(--red)';
    box.insertBefore(d, box.firstChild);
    while (box.children.length > 9) box.removeChild(box.lastChild);
  }

  /* ---------- 实时仪表盘 ---------- */
  var canvasInit = false;
  function initCanvases() {
    if (canvasInit) return;
    canvasInit = true;
    ['matrix', 'wave', 'helix', 'gyro'].forEach(function (id) {
      var c = $(id), r = c.getBoundingClientRect();
      c.width = Math.max(120, Math.round(r.width || 160) * 2);
      c.height = (parseInt(c.getAttribute('height'), 10) || 60) * 2;
    });
    ['wave-l', 'wave-r'].forEach(function (id) {
      var c = $(id); c.width = 180; c.height = 320;
    });
  }
  function drawTelemetry(t) {
    requestAnimationFrame(drawTelemetry);
    if (!$('flanks').classList.contains('open') && !voiceActive) return;
    initCanvases();
    var cs = getComputedStyle(document.documentElement);
    var ink = cs.getPropertyValue('--ink').trim();
    var red = cs.getPropertyValue('--red').trim();
    var line = cs.getPropertyValue('--line-strong').trim();
    var dim = cs.getPropertyValue('--dim').trim();
    var energy = busy ? 1 : voiceActive ? .8 : .28;

    // 01 CORE MATRIX
    var c = $('matrix'), g = c.getContext('2d');
    g.clearRect(0, 0, c.width, c.height);
    g.strokeStyle = line; g.lineWidth = 1;
    var cols = 14, rows = 5, cw = c.width / cols, ch = c.height / rows;
    for (var i = 0; i < cols; i++) for (var j = 0; j < rows; j++) {
      var v = Math.sin(t * .0024 + i * .7 + j * 1.3) * .5 + .5;
      var hot = (i + j * 3 + Math.floor(t / 240)) % 11 === 0;
      g.fillStyle = hot ? red : (v > .55 ? ink : dim);
      g.globalAlpha = hot ? .9 : (.12 + v * energy * .55);
      g.fillRect(i * cw + 2, j * ch + 2, cw - 5, ch - 5);
    }
    g.globalAlpha = 1;
    $('kpi-tps').textContent = String(meta.tps).padStart(4, '0');
    $('kpi-ttft').textContent = meta.ttft ? meta.ttft + ' ms' : '— ms';
    $('kpi-tokens').textContent = meta.tokens + ' tkn';
    $('bar-ctx').style.width = Math.min(96, 14 + meta.tokens / 42) + '%';
    $('kpi-ctx').textContent = Math.min(96, 14 + meta.tokens / 42) + '%';

    // 02 NEURAL WAVEFORM
    c = $('wave'); g = c.getContext('2d');
    g.clearRect(0, 0, c.width, c.height);
    g.strokeStyle = line; g.beginPath(); g.moveTo(0, c.height / 2); g.lineTo(c.width, c.height / 2); g.stroke();
    g.strokeStyle = red; g.lineWidth = 2; g.beginPath();
    for (var x = 0; x <= c.width; x += 3) {
      var y = c.height / 2 + Math.sin(x * .035 + t * .005) * (10 + 16 * energy) * Math.sin(x / c.width * Math.PI) +
        Math.sin(x * .09 - t * .008) * 6 * energy;
      if (x === 0) g.moveTo(x, y); else g.lineTo(x, y);
    }
    g.stroke();

    // 03 QUANTUM HELIX
    c = $('helix'); g = c.getContext('2d');
    g.clearRect(0, 0, c.width, c.height);
    for (var strand = 0; strand < 2; strand++) {
      g.strokeStyle = strand ? dim : red; g.globalAlpha = strand ? .55 : .85; g.lineWidth = 1.6;
      g.beginPath();
      for (var xx = 0; xx <= c.width; xx += 4) {
        var ph = xx * .045 + t * .002 + strand * Math.PI;
        var yy = c.height / 2 + Math.sin(ph) * (c.height * .34);
        if (xx === 0) g.moveTo(xx, yy); else g.lineTo(xx, yy);
      }
      g.stroke();
    }
    g.globalAlpha = .35; g.strokeStyle = ink; g.lineWidth = 1;
    for (var k = 0; k < 12; k++) {
      var xk = k * c.width / 12, phk = xk * .045 + t * .002;
      g.beginPath(); g.moveTo(xk, c.height / 2 + Math.sin(phk) * c.height * .34);
      g.lineTo(xk, c.height / 2 - Math.sin(phk) * c.height * .34); g.stroke();
    }
    g.globalAlpha = 1;

    // 05 ATTITUDE GYRO
    c = $('gyro'); g = c.getContext('2d');
    g.clearRect(0, 0, c.width, c.height);
    var cx = c.width / 2, cy = c.height / 2, rad = Math.min(cx, cy) * .72;
    g.strokeStyle = line; g.lineWidth = 1.2;
    g.beginPath(); g.ellipse(cx, cy, rad, rad * (.35 + Math.sin(t * .001) * .18), t * .0006, 0, Math.PI * 2); g.stroke();
    g.beginPath(); g.ellipse(cx, cy, rad * .7, rad, -t * .0004, 0, Math.PI * 2); g.stroke();
    g.strokeStyle = red;
    g.beginPath(); g.arc(cx, cy, rad * .28, 0, Math.PI * 2); g.stroke();
    g.fillStyle = red; g.fillRect(cx - 2, cy - 2, 4, 4);

    // 语音波形
    if (voiceActive) {
      ['wave-l', 'wave-r'].forEach(function (id, idx) {
        var cc = $(id), gg = cc.getContext('2d');
        gg.clearRect(0, 0, cc.width, cc.height);
        var amp = busy && idx === 1 ? 1 : (!muted && idx === 0 ? .8 : .15);
        for (var b = 0; b < 22; b++) {
          var hh = (8 + (Math.sin(t * .011 + b * .8 + idx * 3) * .5 + .5) * 78 * amp);
          gg.fillStyle = idx === 0 ? red : ink;
          gg.globalAlpha = .45 + .5 * Math.sin(b * .5 + t * .006);
          var bw = cc.width / 28;
          gg.fillRect(b * (bw + 2), cc.height / 2 - hh / 2, bw, hh);
        }
        gg.globalAlpha = 1;
      });
    }
  }
  requestAnimationFrame(drawTelemetry);

  /* ---------- Markdown 轻量渲染（离线安全） ---------- */
  function esc(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function md(text) {
    var blocks = [], codeIdx = 0;
    text = text.replace(/```(\w*)\n?([\s\S]*?)```/g, function (_, lang, code) {
      blocks.push('<pre><code>' + esc(code.replace(/\n$/, '')) + '</code></pre>');
      return '\u0000CODE' + (codeIdx++) + '\u0000';
    });
    var lines = text.split('\n'), out = [], inTable = false, inList = false;
    function closeList() { if (inList) { out.push('</ul>'); inList = false; } }
    function closeTable() { if (inTable) { out.push('</tbody></table>'); inTable = false; } }
    for (var i = 0; i < lines.length; i++) {
      var l = lines[i];
      if (/^\u0000CODE\d+\u0000$/.test(l.trim())) { closeList(); closeTable(); out.push(blocks[Number(l.trim().slice(5, -1))]); continue; }
      if (/^\s*\|.*\|\s*$/.test(l)) {
        if (/^\s*\|[\s:|-]+\|\s*$/.test(l)) continue;
        var cells = l.trim().replace(/^\||\|$/g, '').split('|').map(function (x) { return x.trim(); });
        if (!inTable) { inTable = true; out.push('<table><thead><tr>' + cells.map(function (x) { return '<th>' + inline(x) + '</th>'; }).join('') + '</tr></thead><tbody>'); }
        else out.push('<tr>' + cells.map(function (x) { return '<td>' + inline(x) + '</td>'; }).join('') + '</tr>');
        continue;
      }
      closeTable();
      var h = l.match(/^(#{1,3})\s+(.+)$/);
      if (h) { closeList(); out.push('<h' + h[1].length + '>' + inline(h[2]) + '</h' + h[1].length + '>'); continue; }
      if (/^\s*[-*]\s+/.test(l)) {
        if (!inList) { inList = true; out.push('<ul>'); }
        out.push('<li>' + inline(l.replace(/^\s*[-*]\s+/, '')) + '</li>'); continue;
      }
      closeList();
      if (/^>\s?/.test(l)) { out.push('<blockquote>' + inline(l.replace(/^>\s?/, '')) + '</blockquote>'); continue; }
      if (!l.trim()) continue;
      out.push('<p>' + inline(l) + '</p>');
    }
    closeList(); closeTable();
    return out.join('');
  }
  function inline(s) {
    return esc(s)
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1');
  }

  /* ---------- 对话引擎 ---------- */
  function toolCategory(name) {
    var n = (name || '').toLowerCase();
    if (/shell|exec|run|terminal/.test(n)) return ['cat-shell', '⌘'];
    if (/file|read|write|edit/.test(n)) return ['cat-file', '≡'];
    if (/web|search|browser|fetch/.test(n)) return ['cat-web', '◎'];
    if (/code|patch|lint|inspect/.test(n)) return ['cat-code', '⟨⟩'];
    return ['cat-node', '◈'];
  }
  function addToolNode(id, name, arg) {
    var chain = currentReply && currentReply.chain;
    if (!chain) return;
    var cat = toolCategory(name);
    var el = document.createElement('div');
    el.className = 'tool-node ' + cat[0];
    el.dataset.tid = id;
    el.innerHTML = '<span class="sym">' + cat[1] + '</span><span class="nm">' + esc(name || 'node.exec') +
      '</span><span class="arg">' + esc((arg || '').slice(0, 70)) + '</span><span class="st">RUNNING</span>';
    chain.appendChild(el);
    meta.tools++;
    $('kpi-tools').textContent = meta.tools;
    $('bar-tools').style.width = Math.min(100, meta.tools * 9) + '%';
    addTrail((name || 'node').split('.')[0], true);
    if (island) islandStart(name);
    syncCore({ state: 'tool', tool: { phase: 'start', id: id, name: name } });
    scrollChat();
  }
  function endToolNode(id, ok) {
    if (currentReply && currentReply.chain) {
      var el = currentReply.chain.querySelector('[data-tid="' + id + '"]');
      if (!el) {
        var nodes = currentReply.chain.querySelectorAll('.tool-node');
        for (var i = nodes.length - 1; i >= 0; i--) {
          if (!nodes[i].classList.contains('done')) { el = nodes[i]; break; }
        }
      }
      if (el) { el.classList.add('done'); el.querySelector('.st').textContent = ok === false ? 'FAILED' : 'DONE'; }
    }
    syncCore({ tool: { phase: 'end', id: id, name: '', ok: ok !== false } });
  }
  function addTrail(label, live) {
    var tr = $('trail');
    if (tr.children.length > 7) tr.removeChild(tr.firstChild);
    var s = document.createElement('span');
    if (live) s.className = 'live';
    s.textContent = (live ? '▸ ' : '✓ ') + label;
    tr.appendChild(s);
    tr.scrollLeft = tr.scrollWidth;
  }
  function scrollChat() { $('chat').scrollTop = $('chat').scrollHeight; }
  function enterChat() {
    $('chat').classList.add('active');
    $('chat').classList.remove('landing');
    $('hero').classList.add('hidden');
    $('gesture').classList.remove('on');
    syncCore({ safe: [0, 80, innerWidth, innerHeight - 150] });
  }
  function sendPrompt(text) {
    text = (text || '').trim();
    if (!text || busy) return;
    enterChat();
    var msgs = $('messages');
    var u = document.createElement('div');
    u.className = 'msg user';
    u.innerHTML = '<div class="ava">◈</div><div class="bubble"><div class="meta"><b>JINGZHAO 01</b><span>INPUT</span></div><div class="body">' + inline(text).replace(/\n/g, '<br>') + '</div></div>';
    msgs.appendChild(u);

    var a = document.createElement('div');
    a.className = 'msg bot';
    a.innerHTML = '<div class="ava">V</div><div class="bubble"><div class="meta"><b>VIZOR // HERMES</b><span id="reply-ttft">STREAMING</span></div>' +
      '<div class="tool-chain"></div><div class="body"></div></div>';
    msgs.appendChild(a);
    currentReply = { root: a, body: a.querySelector('.body'), chain: a.querySelector('.tool-chain'), raw: '' };

    busy = true;
    meta = { tps: 0, ttft: 0, tokens: 0, tools: 0 };
    $('state-label').textContent = 'COMPUTING';
    $('hero-state').textContent = 'TOOL LINK ACTIVE';
    $('dock-status').textContent = 'INFERENCE / 推理中';
    $('cmp-send').disabled = true;
    syncCore({ state: 'thinking', alive: true, impulse: true });
    islandStart('NEURAL TASK');
    log('PROMPT DISPATCHED · ' + text.slice(0, 24));
    scrollChat();
    call('sendPrompt', text);
  }
  function finishTurn() {
    busy = false;
    currentReply = null;
    $('state-label').textContent = voiceActive ? 'VOICE LINK' : 'STANDBY';
    $('hero-state').textContent = 'TOPOLOGY LOCKED';
    $('hero-sub').textContent = 'DARK MATTER';
    $('dock-status').textContent = 'STANDBY / 待命';
    $('cmp-send').disabled = false;
    addTrail('RECEIPT', false);
    syncCore({ state: voiceActive ? 'listening' : 'idle', alive: false, tether: { on: false }, tokenRate: 0 });
    setTimeout(function () { if (!busy) islandStop(); }, 1400);
    scrollChat();
  }

  /* ---------- 灵动岛 ---------- */
  var island = $('island'), islT = null;
  function islandStart(title) {
    $('isl-title').textContent = (title || 'NEURAL TASK').toUpperCase();
    island.classList.add('on');
    clearInterval(islT);
    var s = Date.now();
    islT = setInterval(function () {
      var sec = (Date.now() - s) / 1000;
      $('isl-time').textContent = sec.toFixed(1) + 's';
      island.classList.toggle('warn', sec > 10);
      if (sec > 10) $('isl-sub').textContent = '长耗时任务 · 持续监控中';
      $('isl-tps').textContent = meta.tps;
      $('isl-ttft').textContent = meta.ttft ? meta.ttft + 'ms' : '—';
      $('isl-steps').textContent = meta.tools;
    }, 100);
  }
  function islandStop() { island.classList.remove('on', 'warn', 'expanded'); clearInterval(islT); }
  $('isl-expand').addEventListener('click', function () { island.classList.toggle('expanded'); });
  $('isl-main').addEventListener('click', function (e) {
    if (e.target.id === 'isl-expand') return;
    $('chat').scrollTo({ top: 0, behavior: 'smooth' });
    syncCore({ burst: true });
  });

  /* ---------- 原生事件入口 ---------- */
  window.VizorNative = {
    onReady: function () {
      setupSafeArea();
      var raw = call('getSettings');
      if (raw) { try { settings = JSON.parse(raw); } catch (e) {} }
      grade = settings.grade || 'obsidian';
      applyGrade(grade, false);
      if (settings.coreOn === false) setCore(false);
      $('sub-model').textContent = settings.model ? settings.model.toUpperCase() : 'DEMO CORE';
      $('sub-gw').textContent = settings.endpoint ? 'REMOTE' : 'LOCAL';
      $('uplink-voice').textContent = settings.ttsMode === 'minimax' ? 'MINIMAX 2.8' : 'ANDROID TTS';
      var hist = call('getHistory');
      if (hist) {
        try {
          var arr = JSON.parse(hist);
          if (arr.length) {
            enterChat();
            arr.forEach(function (m) {
              var d = document.createElement('div');
              d.className = 'msg ' + (m.role === 'user' ? 'user' : 'bot');
              d.innerHTML = '<div class="ava">' + (m.role === 'user' ? '◈' : 'V') + '</div><div class="bubble"><div class="meta"><b>' +
                (m.role === 'user' ? 'JINGZHAO 01' : 'VIZOR // HERMES') + '</b><span>ARCHIVE</span></div><div class="body">' +
                (m.role === 'user' ? inline(m.content).replace(/\n/g, '<br>') : md(m.content)) + '</div></div>';
              $('messages').appendChild(d);
            });
            scrollChat();
          }
        } catch (e) {}
      }
      log('COCKPIT ONLINE · VIZOR 2.8', true);
      setTimeout(function () { syncCore({ state: 'idle', standby: forms[formIdx] }); }, 400);
    },
    onEvent: function (raw) {
      var e;
      try { e = typeof raw === 'string' ? JSON.parse(raw) : raw; } catch (_) { return; }
      switch (e.type) {
        case 'turn_start':
          $('isl-sub').textContent = '同步核心信号…';
          break;
        case 'tool_start':
          addToolNode(e.id || ('t' + Math.random()), e.name, e.args);
          $('isl-sub').textContent = (e.name || 'tool') + ' · ' + (e.args || '执行中');
          appendTimeline((e.name || 'node') + ' / START');
          break;
        case 'tool_args':
          appendTimeline((e.id || 'tool') + ' · ' + String(e.args || '').slice(0, 48));
          break;
        case 'tool_end':
          endToolNode(e.id, e.ok);
          appendTimeline((e.name || 'tool') + ' / ' + (e.ok === false ? 'FAILED' : 'DONE'));
          break;
        case 'ttft':
          meta.ttft = e.ms || 0;
          if (currentReply) {
            var tt = currentReply.root.querySelector('#reply-ttft');
            if (tt) tt.textContent = 'TTFT ' + meta.ttft + 'ms';
          }
          break;
        case 'token':
          if (!currentReply) return;
          currentReply.raw += e.text;
          currentReply.body.innerHTML = md(currentReply.raw) + '<span class="cursor"></span>';
          meta.tokens += e.text.length;
          syncCore({ state: 'thinking', tokenRate: .55, tether: { on: true } });
          scrollChat();
          break;
        case 'meta':
          meta.tps = e.tps || 0;
          $('isl-sub').textContent = '输出完成 · ' + meta.tps + ' TOK/S';
          syncCore({ tps: meta.tps, tokenRate: 0 });
          log('TURN COMPLETE · ' + meta.tps + ' TOK/S', true);
          break;
        case 'turn_end':
          if (currentReply) currentReply.body.innerHTML = md(currentReply.raw);
          if (voiceActive) call('speak', currentReply ? currentReply.raw : '');
          else if (settings.autoSpeak && currentReply) call('speak', currentReply.raw);
          finishTurn();
          break;
        case 'error':
          toast(e.message || '发生错误');
          log('ERROR · ' + (e.message || ''), true);
          break;
        case 'toast':
          toast(e.message || '');
          break;
        case 'settings_saved':
          settings = e.settings || settings;
          $('sub-model').textContent = settings.model ? settings.model.toUpperCase() : 'DEMO CORE';
          $('sub-gw').textContent = settings.endpoint ? 'REMOTE' : 'LOCAL';
          $('uplink-voice').textContent = settings.ttsMode === 'minimax' ? 'MINIMAX 2.8' : 'ANDROID TTS';
          toast('设置已保存 / SAVED');
          break;
        case 'history_cleared':
          $('messages').innerHTML = '';
          $('trail').innerHTML = '';
          $('chat').classList.remove('active');
          $('hero').classList.remove('hidden');
          $('gesture').classList.add('on');
          toast('会话已清除');
          break;
        case 'voice_state':
          onVoiceState(e.state);
          break;
      }
    },
    onTranscript: function (text, partial) {
      if (!voiceActive) return;
      $('vh-partial').textContent = text;
      $('vh-caption').textContent = partial ? '收音中 · LIVE TRANSCRIPT' : '已识别 · DISPATCHING';
      if (!partial && text.trim()) {
        setTimeout(function () { sendPrompt(text); }, 180);
      }
    },
    onVoiceState: onVoiceState
  };
  function onVoiceState(st) {
    if (st === 'level:') return;
    if (st === 'listening') {
      $('vh-caption').textContent = '正在聆听 · 请说出指令';
      syncCore({ state: 'listening' });
    } else if (st === 'speaking') {
      $('vh-caption').textContent = '语音播报中 · 开口可打断';
      syncCore({ state: 'speaking', reading: true });
    } else if (st === 'idle') {
      syncCore({ state: voiceActive ? 'listening' : 'idle', reading: false });
    }
  }
  function appendTimeline(s) {
    var box = $('isl-timeline'), d = document.createElement('div');
    d.textContent = s;
    box.insertBefore(d, box.firstChild);
    while (box.children.length > 8) box.removeChild(box.lastChild);
  }

  /* ---------- 顶栏控制 ---------- */
  $('controlbar').addEventListener('click', function (e) {
    var b = e.target.closest('button'); if (!b) return;
    var a = b.dataset.act;
    if (a === 'grade') applyGrade(grades[(grades.indexOf(grade) + 1) % grades.length], true);
    else if (a === 'core') setCore(!coreOn);
    else if (a === 'form') setForm(formIdx + 1);
    else if (a === 'telemetry') toggleFlanks();
    else if (a === 'voice') voiceActive ? stopVoice() : startVoice();
    else if (a === 'dormant') toggleDormant(true);
    else if (a === 'cmd') openPalette();
    call('haptic', 12);
  });
  function toggleFlanks(force) {
    var f = $('flanks'), on = force === undefined ? !f.classList.contains('open') : force;
    f.classList.toggle('open', on);
    f.classList.toggle('collapsed', !on);
    $('gesture').classList.toggle('on', !on && !$('chat').classList.contains('active'));
    if (on) initCanvases();
    var L = $('flanks').getBoundingClientRect(), R = document.querySelector('.flank.right').getBoundingClientRect();
    coreSend({ safe: on ? [Math.round(L.right + 6), 90, Math.round(R.left - 6), innerHeight - 150]
                       : [0, 84, innerWidth, innerHeight - 150] });
  }
  $('cmp-plus').addEventListener('click', toggleFlanks);

  /* ---------- 快捷动作 / 输入 ---------- */
  $('quick-row').addEventListener('click', function (e) {
    var b = e.target.closest('button'); if (b) sendPrompt(b.dataset.q);
  });
  $('cmp-send').addEventListener('click', function () { sendPrompt($('input').value); $('input').value = ''; });
  $('input').addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); sendPrompt($('input').value); $('input').value = ''; }
  });
  $('input').addEventListener('input', function () { coreSend({ keyPulse: true }); });

  /* ---------- 语音驾驶舱 ---------- */
  function startVoice() {
    voiceActive = true;
    document.body.classList.add('voice-on');
    $('hero').classList.add('hidden');
    $('voice-hud').classList.add('on');
    $('cmp-voice').classList.add('on');
    $('state-label').textContent = 'VOICE LINK';
    $('vh-caption').textContent = '正在接入神经链路…';
    $('vh-partial').textContent = '';
    $('uplink-voice').textContent = 'LISTENING';
    $('gesture').classList.remove('on');
    syncCore({ state: 'listening', alive: true });
    call('startVoice');
    log('VOICE LINK · FULL DUPLEX', true);
  }
  function stopVoice() {
    voiceActive = false;
    document.body.classList.remove('voice-on');
    if (!$('chat').classList.contains('active')) $('hero').classList.remove('hidden');
    $('voice-hud').classList.remove('on');
    $('cmp-voice').classList.remove('on');
    $('state-label').textContent = 'STANDBY';
    $('uplink-voice').textContent = settings.ttsMode === 'minimax' ? 'MINIMAX 2.8' : 'ANDROID TTS';
    call('stopVoice');
    syncCore({ state: 'idle', alive: false });
    log('VOICE LINK · CLOSED');
  }
  $('cmp-voice').addEventListener('click', function () { voiceActive ? stopVoice() : startVoice(); });
  $('vh-end').addEventListener('click', stopVoice);
  $('vh-listen').addEventListener('click', function () { muted = false; call('startListening'); });
  $('vh-mute').addEventListener('click', function () {
    muted = !muted;
    $('vh-mute').textContent = muted ? '取消静音' : '静音';
    if (muted) call('stopSpeak'); else call('startListening');
  });

  /* ---------- 划词探针 ---------- */
  var probe = $('probe');
  function hideProbe() { probe.classList.remove('on'); }
  function checkSelection() {
    var sel = window.getSelection();
    selectedText = sel ? String(sel).trim() : '';
    if (!selectedText || !$('chat').classList.contains('active')) { hideProbe(); return; }
    var range = sel.getRangeAt(0), rect = range.getBoundingClientRect();
    if (rect.width < 4) { hideProbe(); return; }
    probe.classList.add('on');
    var pb = probe.getBoundingClientRect();
    probe.style.left = Math.max(8, Math.min(innerWidth - pb.width - 8, rect.left + rect.width / 2 - pb.width / 2)) + 'px';
    probe.style.top = Math.max(80, rect.top - pb.height - 8) + 'px';
  }
  document.addEventListener('selectionchange', function () { setTimeout(checkSelection, 180); });
  probe.addEventListener('click', function (e) {
    var b = e.target.closest('button'); if (!b) return;
    var act = b.dataset.probe, txt = selectedText;
    hideProbe();
    if (act === 'copy') call('copyText', txt);
    else if (act === 'quote') { $('input').value = '> ' + txt + '\n'; $('input').focus(); }
    else if (act === 'ask') sendPrompt('结合上下文进一步解释：' + txt);
    else if (act === 'explain') sendPrompt('请用更通俗的方式解释这段话：「' + txt + '」');
  });

  /* ---------- 命令面板 ---------- */
  var COMMANDS = [
    ['切换光学色阶', 'OBSIDIAN / PAPER / DIM', function () { applyGrade(grades[(grades.indexOf(grade) + 1) % grades.length], true); }],
    ['切换核心拓扑', 'MÖBIUS / HALO / CROWN / ∞', function () { setForm(formIdx + 1); }],
    ['核心背景显示', 'CORE / OFF', function () { setCore(!coreOn); }],
    ['遥测仪表台 01–08', 'FLANK TELEMETRY', function () { toggleFlanks(); }],
    ['开始 / 结束语音对话', 'FULL DUPLEX VOICE', function () { voiceActive ? stopVoice() : startVoice(); }],
    ['径向控制轮盘', 'RADIAL DIAL · ALT+Q', function () { openRadial(); }],
    ['休眠建筑时钟', 'DORMANT', function () { toggleDormant(true); }],
    ['核心拓扑翻转', 'INVERT · DOUBLE TAP', function () { coreSend({ invert: true, burst: true }); }],
    ['核心爆炸视图', 'EXPLODE · HOLD RELEASE', function () { coreSend({ explode: true }); }],
    ['核心扫描脉冲', 'SCAN', function () { coreSend({ scan: true }); }],
    ['打开网关设置', 'UPLINK NODE', function () { openSettings(); }],
    ['清除会话历史', 'CLEAR SESSION', function () { call('clearHistory'); }],
    ['重播开机简报', 'BOOT BRIEFING', function () { call('saveSettings', JSON.stringify(Object.assign({}, settings, { bootEnabled: true }))); toast('下次启动播放开机简报'); }]
  ];
  function renderPalette(q) {
    var list = $('pal-list'); list.innerHTML = '';
    var items = COMMANDS.filter(function (c) { return !q || (c[0] + c[1]).toLowerCase().indexOf(q.toLowerCase()) >= 0; });
    palIdx = Math.max(0, Math.min(palIdx, items.length - 1));
    items.forEach(function (c, i) {
      var d = document.createElement('div');
      d.className = 'pal-item' + (i === palIdx ? ' sel' : '');
      d.innerHTML = '<span>' + esc(c[0]) + '</span><small>' + esc(c[1]) + '</small>';
      d.addEventListener('click', function () { closePalette(); c[2](); });
      list.appendChild(d);
    });
    renderPalette.items = items;
  }
  function openPalette() { $('palette').classList.add('on'); $('pal-q').value = ''; palIdx = 0; renderPalette(''); $('pal-q').focus(); }
  function closePalette() { $('palette').classList.remove('on'); $('pal-q').blur(); }
  $('pal-q').addEventListener('input', function () { palIdx = 0; renderPalette($('pal-q').value); });
  $('pal-q').addEventListener('keydown', function (e) {
    var items = renderPalette.items || [];
    if (e.key === 'ArrowDown') { palIdx = Math.min(items.length - 1, palIdx + 1); renderPalette($('pal-q').value); }
    else if (e.key === 'ArrowUp') { palIdx = Math.max(0, palIdx - 1); renderPalette($('pal-q').value); }
    else if (e.key === 'Enter' && items[palIdx]) { e.preventDefault(); closePalette(); items[palIdx][2](); }
  });
  $('palette').addEventListener('click', function (e) { if (e.target === $('palette')) closePalette(); });

  /* ---------- 径向轮盘 ---------- */
  var RADIAL = [
    ['◈', '形态', function () { setForm(formIdx + 1); }],
    ['●', '色阶', function () { applyGrade(grades[(grades.indexOf(grade) + 1) % grades.length], true); }],
    ['≡', '仪表', function () { toggleFlanks(); }],
    ['⌁', '语音', function () { voiceActive ? stopVoice() : startVoice(); }],
    ['✕', '翻转', function () { coreSend({ invert: true }); }],
    ['◉', '扫描', function () { coreSend({ scan: true }); }],
    ['☾', '休眠', function () { toggleDormant(true); }],
    ['⌘', '命令', function () { openPalette(); }]
  ];
  function openRadial() {
    var box = $('rad-items'); box.innerHTML = '';
    RADIAL.forEach(function (r, i) {
      var a = (i / RADIAL.length) * Math.PI * 2 - Math.PI / 2;
      var b = document.createElement('button');
      b.style.left = (120 + Math.cos(a) * 86) + 'px';
      b.style.top = (120 + Math.sin(a) * 86) + 'px';
      b.innerHTML = '<b>' + r[0] + '</b><span>' + r[1] + '</span>';
      b.addEventListener('click', function () { closeRadial(); r[2](); });
      box.appendChild(b);
    });
    $('radial').classList.add('on');
  }
  function closeRadial() { $('radial').classList.remove('on'); }
  $('radial').addEventListener('click', function (e) { if (e.target === $('radial')) closeRadial(); });

  /* ---------- 休眠时钟 ---------- */
  function toggleDormant(on) {
    $('dormant').classList.toggle('on', on);
    syncCore({ dormant: on, state: on ? 'idle' : (busy ? 'thinking' : 'idle') });
  }
  $('dormant').addEventListener('click', function () { toggleDormant(false); });

  /* ---------- 设置抽屉 ---------- */
  function openSettings() {
    var s = settings;
    $('set-endpoint').value = s.endpoint || '';
    $('set-apikey').value = s.apiKey || '';
    $('set-model').value = s.model || 'hermes-agent';
    $('set-prompt').value = s.systemPrompt || '';
    $('set-autospeak').checked = !!s.autoSpeak;
    $('set-boot').checked = s.bootEnabled !== false;
    $('set-ttsmode').value = s.ttsMode || 'android';
    $('set-minimaxkey').value = s.minimaxKey || '';
    $('settings').classList.add('on');
  }
  function closeSettings() { $('settings').classList.remove('on'); $('pal-q').blur(); }
  $('set-close').addEventListener('click', closeSettings);
  $('settings').addEventListener('click', function (e) { if (e.target === $('settings')) closeSettings(); });
  $('set-save').addEventListener('click', function () {
    var s = {
      endpoint: $('set-endpoint').value.trim(),
      apiKey: $('set-apikey').value.trim(),
      model: $('set-model').value.trim() || 'hermes-agent',
      systemPrompt: $('set-prompt').value.trim(),
      autoSpeak: $('set-autospeak').checked,
      bootEnabled: $('set-boot').checked,
      ttsMode: $('set-ttsmode').value,
      minimaxKey: $('set-minimaxkey').value.trim()
    };
    call('saveSettings', JSON.stringify(s));
    closeSettings();
  });
  $('set-clear').addEventListener('click', function () { call('clearHistory'); closeSettings(); });
  $('set-reboot').addEventListener('click', function () {
    call('saveSettings', JSON.stringify(Object.assign({}, settings, { bootEnabled: true })));
    toast('下次启动将播放开机简报');
    closeSettings();
  });

  /* ---------- 核心触控手势（拖拽旋转 / 点击变形 / 长按充能 / 双击反转） ---------- */
  var gesture = $('gesture'), gDrag = null, lastTap = 0;
  gesture.addEventListener('pointerdown', function (e) {
    gDrag = { x: e.clientX, y: e.clientY, moved: 0, hold: false };
    gesture.setPointerCapture(e.pointerId);
    gDrag.timer = setTimeout(function () {
      if (gDrag && gDrag.moved < 8) { gDrag.hold = true; coreSend({ hold: true, hx: gDrag.x, hy: gDrag.y }); }
    }, 300);
  });
  gesture.addEventListener('pointermove', function (e) {
    if (!gDrag) { coreSend({ mx: e.clientX / innerWidth - .5, my: e.clientY / innerHeight - .5 }); return; }
    var dx = e.clientX - gDrag.x, dy = e.clientY - gDrag.y;
    gDrag.x = e.clientX; gDrag.y = e.clientY; gDrag.moved += Math.abs(dx) + Math.abs(dy);
    if (gDrag.hold) coreSend({ hold: true, hx: gDrag.x, hy: gDrag.y });
    else {
      if (gDrag.moved >= 8) clearTimeout(gDrag.timer);
      coreSend({ dragDx: dx, dragDy: dy });
    }
  });
  function gestureUp() {
    if (!gDrag) return;
    clearTimeout(gDrag.timer);
    var hold = gDrag.hold, moved = gDrag.moved;
    gDrag = null;
    if (hold) { coreSend({ hold: false, releaseBurst: true }); return; }
    if (moved >= 8) return;
    var now = Date.now();
    if (now - lastTap < 340) { coreSend({ invert: true, burst: true }); log('TOPOLOGY INVERT'); }
    else setForm(formIdx + 1);
    lastTap = now;
  }
  gesture.addEventListener('pointerup', gestureUp);
  gesture.addEventListener('pointercancel', gestureUp);

  /* ---------- 快捷键 & 返回键 ---------- */
  document.addEventListener('keydown', function (e) {
    if (e.ctrlKey && e.shiftKey && e.key.toLowerCase() === 'k') { e.preventDefault(); openPalette(); }
    else if (e.ctrlKey && e.altKey && e.key.toLowerCase() === 'g') { e.preventDefault(); applyGrade(grades[(grades.indexOf(grade) + 1) % grades.length], true); }
    else if (e.ctrlKey && e.altKey && e.key.toLowerCase() === 'h') { e.preventDefault(); setCore(!coreOn); }
    else if (e.altKey && e.key.toLowerCase() === 'q') { e.preventDefault(); openRadial(); }
    else if (e.key === 'Escape') { closePalette(); closeRadial(); closeSettings(); toggleDormant(false); hideProbe(); }
  });
  var longPress = null;
  $('controlbar').addEventListener('touchstart', function () { longPress = setTimeout(openRadial, 700); }, { passive: true });
  $('controlbar').addEventListener('touchend', function () { clearTimeout(longPress); }, { passive: true });
  $('controlbar').addEventListener('touchmove', function () { clearTimeout(longPress); }, { passive: true });

  window.VizorUI = {
    onBack: function () {
      if ($('settings').classList.contains('on')) { closeSettings(); return true; }
      if ($('palette').classList.contains('on')) { closePalette(); return true; }
      if ($('radial').classList.contains('on')) { closeRadial(); return true; }
      if ($('dormant').classList.contains('on')) { toggleDormant(false); return true; }
      if (voiceActive) { stopVoice(); return true; }
      if ($('flanks').classList.contains('open')) { toggleFlanks(false); return true; }
      if ($('chat').classList.contains('active')) {
        $('chat').classList.remove('active');
        $('hero').classList.remove('hidden');
        $('gesture').classList.add('on');
        syncCore({ state: 'idle' });
        return true;
      }
      return false;
    }
  };

  /* ---------- 初始化 ---------- */
  setInterval(clockTick, 1000);
  clockTick();
  applyGrade(grade, false);
  bootCore();
  try {
    var probeCv = document.createElement('canvas');
    if (!(probeCv.getContext('webgl2') || probeCv.getContext('webgl'))) {
      document.documentElement.classList.add('no-webgl');
      $('core-fallback').classList.add('on');
    }
  } catch (err) {
    document.documentElement.classList.add('no-webgl');
    $('core-fallback').classList.add('on');
  }
  $('gesture').classList.add('on');
  log('WEBGL2 CORE · LINKED', true);
  log('SILK PROTOCOL · READY');
})();
