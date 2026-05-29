/**
 * Astralecture frontend — WebSocket chat client
 *
 * Connects to ws://localhost:8080/ws/chat
 * Streams LLM tokens as they arrive and renders them token-by-token.
 */

import './styles/main.css';

const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
const WS_URL = `${protocol}//${window.location.host}/ws/chat`;

// ── DOM refs ───────────────────────────────────────────────────────────────
const messagesEl    = document.getElementById('messages');
const queryInput    = document.getElementById('query-input');
const sendBtn       = document.getElementById('send-btn');
const statusDot     = document.getElementById('status-dot');
const statusLabel   = document.getElementById('status-label');
const sourcesRow    = document.getElementById('sources-row');
const sourcesList   = document.getElementById('sources-list');
const suggestions   = document.querySelectorAll('.suggestion-btn');

// ── State ──────────────────────────────────────────────────────────────────
let ws               = null;
let isStreaming      = false;
let currentAssistantEl = null;   // The <div> we're streaming tokens into

// ── WebSocket setup ────────────────────────────────────────────────────────
function connect() {
  setStatus('connecting');
  ws = new WebSocket(WS_URL);

  ws.onopen = () => {
    setStatus('connected');
    sendBtn.disabled = false;
  };

  ws.onclose = () => {
    setStatus('disconnected');
    sendBtn.disabled = true;
    // Reconnect after 3s
    setTimeout(connect, 3000);
  };

  ws.onerror = () => {
    setStatus('error');
  };

  ws.onmessage = (event) => {
    console.log("WS MESSAGE:", event.data);

    const msg = JSON.parse(event.data);
    handleServerMessage(msg);
  };
}

// ── Message handling ───────────────────────────────────────────────────────
function handleServerMessage({ type, content }) {
  switch (type) {

    case 'token':
      if (!currentAssistantEl) {
        currentAssistantEl = createAssistantMessage();
      }
      // Remove cursor, append token, re-add cursor
      const cursor = currentAssistantEl.querySelector('.cursor');
      if (cursor) cursor.remove();
      currentAssistantEl.textContent += content;
      currentAssistantEl.appendChild(makeCursor());
      messagesEl.scrollTop = messagesEl.scrollHeight;
      break;

    case 'sources':
      try {
        const sources = JSON.parse(content);
        renderSources(sources);
      } catch (e) {}
      break;

    case 'done':
      // Remove streaming cursor
      if (currentAssistantEl) {
        const c = currentAssistantEl.querySelector('.cursor');
        if (c) c.remove();
        currentAssistantEl = null;
      }
      isStreaming = false;
      sendBtn.disabled = false;
      queryInput.disabled = false;
      queryInput.focus();
      break;

    case 'error':
      if (currentAssistantEl) {
        currentAssistantEl.textContent = '⚠ ' + content;
        currentAssistantEl.style.color = 'var(--red)';
        currentAssistantEl = null;
      }
      isStreaming = false;
      sendBtn.disabled = false;
      queryInput.disabled = false;
      break;
  }
}

// ── Send query ─────────────────────────────────────────────────────────────
function sendQuery(text) {
  const query = text.trim();
  if (!query || isStreaming || !ws || ws.readyState !== WebSocket.OPEN) return;

  // Hide welcome message if present
  const welcome = messagesEl.querySelector('.welcome-message');
  if (welcome) welcome.remove();

  // Clear previous sources
  sourcesRow.style.display = 'none';
  sourcesList.innerHTML = '';

  // Add user message
  addUserMessage(query);

  // Mark streaming state
  isStreaming = true;
  sendBtn.disabled = true;
  queryInput.disabled = true;
  queryInput.value = '';
  autoResize(queryInput);

  // Send to backend
  ws.send(JSON.stringify({ type: 'query', content: query }));
}

// ── DOM helpers ────────────────────────────────────────────────────────────
function addUserMessage(text) {
  const wrapper = document.createElement('div');
  wrapper.className = 'message user';
  wrapper.innerHTML = `
    <div class="message-avatar">U</div>
    <div class="message-body">
      <div class="message-role">YOU</div>
      <div class="message-content">${escapeHtml(text)}</div>
    </div>
  `;
  messagesEl.appendChild(wrapper);
  messagesEl.scrollTop = messagesEl.scrollHeight;
}

function createAssistantMessage() {
  const wrapper = document.createElement('div');
  wrapper.className = 'message assistant';
  wrapper.innerHTML = `
    <div class="message-avatar">✦</div>
    <div class="message-body">
      <div class="message-role">ASTRALECTURE</div>
      <div class="message-content"></div>
    </div>
  `;
  messagesEl.appendChild(wrapper);
  messagesEl.scrollTop = messagesEl.scrollHeight;
  const contentEl = wrapper.querySelector('.message-content');
  contentEl.appendChild(makeCursor());
  return contentEl;
}

function makeCursor() {
  const span = document.createElement('span');
  span.className = 'cursor';
  return span;
}

function renderSources(sources) {
  if (!sources || sources.length === 0) return;
  sourcesList.innerHTML = '';
  sources.forEach(({ bodyName, score }) => {
    const chip = document.createElement('span');
    chip.className = 'source-chip';
    chip.textContent = `${bodyName || 'General'} (${(score * 100).toFixed(0)}%)`;
    sourcesList.appendChild(chip);
  });
  sourcesRow.style.display = 'flex';
}

function setStatus(state) {
  statusDot.className = 'status-dot';
  const labels = {
    connecting:   'Connecting…',
    connected:    'Connected',
    disconnected: 'Reconnecting…',
    error:        'Connection error',
  };
  if (state === 'connected') statusDot.classList.add('connected');
  if (state === 'error')     statusDot.classList.add('error');
  statusLabel.textContent = labels[state] || state;
}

function escapeHtml(text) {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

function autoResize(el) {
  el.style.height = 'auto';
  el.style.height = Math.min(el.scrollHeight, 120) + 'px';
}

// ── Event listeners ────────────────────────────────────────────────────────
sendBtn.addEventListener('click', () => sendQuery(queryInput.value));

queryInput.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault();
    sendQuery(queryInput.value);
  }
});

queryInput.addEventListener('input', () => autoResize(queryInput));

suggestions.forEach(btn => {
  btn.addEventListener('click', () => {
    const query = btn.dataset.query;
    queryInput.value = query;
    autoResize(queryInput);
    sendQuery(query);
  });
});

// ── Boot ───────────────────────────────────────────────────────────────────
connect();