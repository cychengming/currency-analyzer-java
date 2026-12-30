async function fetchAPI(endpoint, options = {}) {
    try {
        const method = (options.method || 'GET').toUpperCase();
        const headers = {
            'Content-Type': 'application/json',
            ...options.headers
        };
        if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) {
            const csrfToken = await getCsrfToken();
            if (csrfToken) {
                headers['X-XSRF-TOKEN'] = csrfToken;
            }
        }

        const response = await fetch(`${API_BASE}${endpoint}`, {
            ...options,
            headers,
            credentials: 'include',
        });

        if (response.status === 401) {
            if (window.location.pathname !== '/login.html') {
                window.location.href = '/login.html';
            }
            return null;
        }

        if (!response.ok) {
            console.error(`API Error: ${response.status} ${response.statusText} for ${endpoint}`);
            return null;
        }

        const contentType = response.headers.get('content-type') || '';
        if (!contentType.includes('application/json')) {
            console.error(`Unexpected response content type for ${endpoint}: ${contentType}`);
            return null;
        }

        return await response.json();
    } catch (error) {
        console.error('API Error:', error);
        return null;
    }
}

let selectedPair = 'EUR/USD';
let timeframeUnit = 'days';
let timeframeValue = 30;
let chart = null;
let liveRates = {};
let lastRefreshAt = null;
let refreshInFlight = false;

const DASHBOARD_VIEW_STATE_KEY = 'currencyAnalyzer.dashboardState';

// Backtest state
let btConditions = null;
let btAvailablePairs = [];
let btSeriesOHLC = [];
let btResult = null;
let btSelectedTradeIndex = null;
let btTradeChart = null;
let onboardingDismissed = false;

function readDashboardState() {
    try {
        return JSON.parse(localStorage.getItem(DASHBOARD_VIEW_STATE_KEY) || '{}');
    } catch (_) {
        return {};
    }
}

function writeDashboardState(patch) {
    try {
        const next = { ...readDashboardState(), ...patch };
        localStorage.setItem(DASHBOARD_VIEW_STATE_KEY, JSON.stringify(next));
    } catch (_) {
        // Ignore localStorage errors.
    }
}

function formatSyncTime(value) {
    if (!(value instanceof Date) || Number.isNaN(value.getTime())) {
        return 'Waiting for first sync';
    }

    return value.toLocaleTimeString('en-US', {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit'
    });
}

function updateWorkspaceSummary(options = {}) {
    const selectedPairEl = document.getElementById('workspaceSelectedPair');
    const timeframeEl = document.getElementById('workspaceTimeframe');
    const syncTimeEl = document.getElementById('dashboardSyncTime');
    const syncBadgeEl = document.getElementById('dashboardSyncBadge');

    if (selectedPairEl) {
        selectedPairEl.textContent = selectedPair || '—';
    }

    if (timeframeEl) {
        timeframeEl.textContent = `${timeframeValue} ${timeframeUnit}`;
    }

    if (syncTimeEl) {
        syncTimeEl.textContent = formatSyncTime(lastRefreshAt);
    }

    if (syncBadgeEl) {
        syncBadgeEl.className = 'status-pill';
        if (options.tone) {
            syncBadgeEl.classList.add(`status-pill-${options.tone}`);
        } else {
            syncBadgeEl.classList.add('status-pill-muted');
        }

        syncBadgeEl.textContent = options.message || (lastRefreshAt ? 'Data loaded' : 'Waiting for first sync');
    }
}

function setRefreshButtonState(isRefreshing) {
    const refreshBtn = document.getElementById('refreshDashboardBtn');
    if (!refreshBtn) return;
    refreshBtn.disabled = isRefreshing;
    refreshBtn.textContent = isRefreshing ? 'Refreshing...' : 'Refresh Data';
}

function initOnboardingPanel() {
    try {
        onboardingDismissed = localStorage.getItem(DASHBOARD_ONBOARDING_KEY) === '1';
    } catch (_) {
        onboardingDismissed = false;
    }

    const panel = document.getElementById('onboardingPanel');
    if (!panel) return;
    panel.style.display = onboardingDismissed ? 'none' : 'block';
}

function dismissOnboarding() {
    onboardingDismissed = true;
    try {
        localStorage.setItem(DASHBOARD_ONBOARDING_KEY, '1');
    } catch (_) {
        // Ignore localStorage errors.
    }
    const panel = document.getElementById('onboardingPanel');
    if (panel) panel.style.display = 'none';
}

function updateBacktestGuidance() {
    const days = Number(document.getElementById('btDays')?.value || 0);
    const capital = Number(document.getElementById('btInitialCapital')?.value || 0);
    const stop = Number(document.getElementById('btExitStopLossPct')?.value || 0);
    const takeProfit = Number(document.getElementById('btExitTakeProfitPct')?.value || 0);

    let message = 'Tip: start with 2-5 years of data and a simple entry rule before adding exit signals.';
    let tone = 'info';

    if (days < 90) {
        message = 'History window is short. Use at least 90 days if you want more stable backtest results.';
        tone = 'warning';
    } else if (capital <= 0) {
        message = 'Initial capital must be above 0 to build a valid equity curve.';
        tone = 'error';
    } else if (stop > 0 && takeProfit > 0 && takeProfit <= stop) {
        message = 'Take profit is at or below stop loss. That setup usually gives poor payoff unless win rate is very high.';
        tone = 'warning';
    }

    setInlineBanner('btGuidance', message, tone);
}

function updateTradeDiaryGuidance() {
    const side = String(document.getElementById('tradeDiarySide')?.value || 'long');
    const entry = Number(document.getElementById('tradeDiaryEntryPrice')?.value || 0);
    const stop = Number(document.getElementById('tradeDiaryStopPrice')?.value || 0);
    const quantity = Number(document.getElementById('tradeDiaryQuantity')?.value || 0);
    const reason = String(document.getElementById('tradeDiaryEntryReason')?.value || '').trim();

    let message = 'Write the setup, invalidation, and what would make you exit early. This becomes useful only if it is specific.';
    let tone = 'info';

    if (entry > 0 && stop > 0) {
        const invalidStop = (side === 'long' && stop >= entry) || (side === 'short' && stop <= entry);
        if (invalidStop) {
            message = side === 'long'
                ? 'For a long trade, stop price should be below entry price.'
                : 'For a short trade, stop price should be above entry price.';
            tone = 'error';
        }
    }

    if (tone !== 'error' && quantity > 0 && quantity < 0.01) {
        message = 'Quantity is very small. Double-check units before saving the diary entry.';
        tone = 'warning';
    }

    if (tone === 'info' && reason && reason.length < 20) {
        message = 'Add a more specific entry reason so the diary is useful in review.';
        tone = 'warning';
    }

    setInlineBanner('tradeDiaryModalHint', message, tone);
}

function restoreDashboardState() {
    const state = readDashboardState();

    if (typeof state.selectedPair === 'string') {
        const storedPair = state.selectedPair.trim().toUpperCase();
        if (/^[A-Z0-9]+\/[A-Z]{3}$/.test(storedPair)) {
            selectedPair = storedPair;
        }
    }

    if (['days', 'weeks', 'months'].includes(state.timeframeUnit)) {
        timeframeUnit = state.timeframeUnit;
    }

    const storedTimeframeValue = Number(state.timeframeValue);
    if (Number.isFinite(storedTimeframeValue) && storedTimeframeValue > 0) {
        timeframeValue = storedTimeframeValue;
    }

    renderTimeframeOptions(timeframeUnit);

    const timeframeUnitEl = document.getElementById('timeframeUnit');
    const timeframeValueEl = document.getElementById('timeframeValue');
    if (timeframeUnitEl) timeframeUnitEl.value = timeframeUnit;
    if (timeframeValueEl) timeframeValueEl.value = String(timeframeValue);

    const activePage = typeof state.activePage === 'string' ? state.activePage : 'overview';
    switchPage(activePage);
    updateWorkspaceSummary();
}

async function initDashboard() {
    const authenticated = await checkAuth();
    if (!authenticated) return;

    // Show dashboard
    const dashboard = document.getElementById('dashboard');
    if (dashboard) {
        dashboard.classList.add('show');
    }

    loadPages();
    initTimeframeControls();
    initOnboardingPanel();
    if (typeof initSettingsPage === 'function') initSettingsPage();
    if (typeof initMarketsAndAlertsV2 === 'function') initMarketsAndAlertsV2();
    restoreDashboardState();
    await loadSettings();
    await loadAlertPreferences();
    await refreshData();
    connectLiveRateSocket();
}

function loadPages() {
    const container = document.getElementById('pagesContainer');

    container.innerHTML = `
        <!-- Markets Page (Binance-style 2-Step Flow: Overview Table -> Pair Detail) -->
        <div id="overview" class="page active page-shell">
            <!-- Step 1: Markets Directory Table (Live WebSocket Price + 24h Change) -->
            <div id="marketsListView">
                <div class="mkt-highlights">
                    <div class="mkt-highlight-card">
                        <div class="mkt-highlight-head">
                            <span>Top Movers (24h)</span>
                            <span>Click to inspect</span>
                        </div>
                        <div id="mktHighlightMovers"><div class="muted-copy">Loading markets...</div></div>
                    </div>
                    <div class="mkt-highlight-card">
                        <div class="mkt-highlight-head">
                            <span>My Favorites</span>
                            <span id="mktHighlightFavCount">0 pinned</span>
                        </div>
                        <div id="mktHighlightFavs"><div class="muted-copy">Star pairs below to pin them.</div></div>
                    </div>
                    <div class="mkt-highlight-card">
                        <div class="mkt-highlight-head">
                            <span>My Armed Alerts</span>
                            <button type="button" class="app-link-btn" onclick="switchPage('alerts')">Manage →</button>
                        </div>
                        <div id="mktHighlightAlerts"><div class="muted-copy">No armed rules yet.</div></div>
                    </div>
                </div>

                <div class="card">
                    <div class="mkt-toolbar">
                        <div class="mkt-cat-pills" id="mktCategoryPills">
                            <button type="button" class="mkt-pill active" data-mkt-cat="all">All Markets</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="fav">★ Favorites</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="FX">FX</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="Metals">Metals</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="Energy">Energy</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="Indices">Indices</button>
                            <button type="button" class="mkt-pill" data-mkt-cat="Agri">Agri</button>
                        </div>
                        <div class="mkt-toolbar-right">
                            <div class="mkt-live-pill" id="mktLiveStatus" title="WebSocket live quote status">
                                <span class="mkt-live-dot mkt-live-dot-connecting" aria-hidden="true"></span>
                                <span class="mkt-live-label">Connecting WS…</span>
                                <span class="mkt-live-time"></span>
                            </div>
                            <input type="text" id="mktTableFilter" placeholder="Filter symbol or name..." style="width: 220px; padding: 7px 10px; font-size: 13px;">
                        </div>
                    </div>

                    <div class="mkt-table-wrap">
                        <table class="mkt-table">
                            <thead>
                                <tr>
                                    <th style="width:36px;"></th>
                                    <th>Market</th>
                                    <th>Category</th>
                                    <th style="text-align:right;">Price</th>
                                    <th style="text-align:right;">24h Change</th>
                                    <th>My Alerts</th>
                                    <th style="text-align:right;">Actions</th>
                                </tr>
                            </thead>
                            <tbody id="marketsTableBody">
                                <tr><td colspan="7" class="loading">Loading live markets...</td></tr>
                            </tbody>
                        </table>
                    </div>
                </div>
            </div>

            <!-- Step 2: Pair Detail View (Reveals Live Spot, Chart + Alert Lines, Pair Rules) -->
            <div id="marketDetailView" hidden>
                <div class="mkt-detail-bar">
                    <div class="mkt-detail-left">
                        <button type="button" class="btn-secondary app-compact-btn" onclick="showMarketsListView()">← Markets</button>
                        <button type="button" class="mkt-star-btn unstarred" id="detailStarBtn" aria-label="Toggle favorite">☆</button>
                        <div>
                            <div style="display:flex; align-items:center; gap:8px;">
                                <select id="detailPairSelect" class="mkt-detail-select" aria-label="Switch market pair"></select>
                                <span id="selectedPair" hidden>EUR/USD</span>
                                <span class="mkt-badge mkt-badge-muted" id="detailCategoryBadge">FX</span>
                            </div>
                            <div class="mkt-pair-sub" id="detailAssetName">—</div>
                        </div>

                        <div class="mkt-detail-stats">
                            <div>
                                <div class="mkt-spot-big" id="detailSpotPrice">—</div>
                                <div class="mkt-stat-val" id="detailChangeText">—</div>
                            </div>
                            <div>
                                <div class="mkt-stat-label">Period High</div>
                                <div class="mkt-stat-val" id="detailPeriodHigh">—</div>
                            </div>
                            <div>
                                <div class="mkt-stat-label">Period Low</div>
                                <div class="mkt-stat-val" id="detailPeriodLow">—</div>
                            </div>
                            <div>
                                <div class="mkt-stat-label">My Armed Rules</div>
                                <div class="mkt-stat-val" id="detailArmedCount">0 active</div>
                            </div>
                            <div>
                                <div class="mkt-stat-label">Live Feed</div>
                                <div class="mkt-live-pill mkt-live-pill-compact" id="detailLiveStatus">
                                    <span class="mkt-live-dot mkt-live-dot-connecting" aria-hidden="true"></span>
                                    <span class="mkt-live-label">Connecting WS…</span>
                                    <span class="mkt-live-time"></span>
                                </div>
                            </div>
                        </div>
                    </div>

                    <div style="display:flex; gap:8px; flex-wrap:wrap;">
                        <button type="button" class="btn-primary app-compact-btn" id="detailSetAlertBtn">+ Set Alert</button>
                        <button type="button" class="btn-secondary app-compact-btn" id="detailAskAiBtn">Ask AI</button>
                    </div>
                </div>

                <div class="card">
                    <div class="panel-toolbar" style="margin-bottom: 12px;">
                        <div class="mkt-tf-pills" id="detailTimeframePills">
                            <button type="button" class="mkt-pill" data-tf-days="7">1W</button>
                            <button type="button" class="mkt-pill active" data-tf-days="30">1M</button>
                            <button type="button" class="mkt-pill" data-tf-days="90">3M</button>
                            <button type="button" class="mkt-pill" data-tf-days="180">6M</button>
                            <button type="button" class="mkt-pill" data-tf-days="365">1Y</button>
                        </div>
                        <span class="muted-copy" id="detailOverlayLegend">Armed price alert lines appear on chart</span>
                    </div>
                    <div class="chart-container" style="height: 360px; margin: 8px 0;">
                        <canvas id="priceChart"></canvas>
                        <div id="chartEmpty" class="loading" style="display:none;">No historical data available</div>
                    </div>
                </div>

                <div class="card">
                    <div class="panel-toolbar" style="margin-bottom: 14px;">
                        <div class="mkt-cat-pills">
                            <button type="button" class="mkt-pill active" data-detail-tab="rules">My Alert Rules (<span id="detailTabRuleCount">0</span>)</button>
                            <button type="button" class="mkt-pill" data-detail-tab="signals">Triggered History</button>
                            <button type="button" class="mkt-pill" data-detail-tab="actions">Quick Lab &amp; Trade</button>
                        </div>
                        <button type="button" class="app-link-btn" id="detailSubAddRuleBtn">+ New Rule for Pair</button>
                    </div>
                    <div id="detailPanelRules"></div>
                    <div id="detailPanelSignals" hidden></div>
                    <div id="detailPanelActions" hidden>
                        <div class="grid-2" style="margin-bottom:0;">
                            <div class="rule-row-card" style="margin:0;">
                                <div>
                                    <strong>Run Strategy Backtest</strong>
                                    <div class="muted-copy">Validate a rule on this pair's historical data.</div>
                                </div>
                                <button type="button" class="btn-secondary" onclick="if (typeof openBacktestForSelectedPair === 'function') openBacktestForSelectedPair();">Open Backtest →</button>
                            </div>
                            <div class="rule-row-card" style="margin:0;">
                                <div>
                                    <strong>Open Paper Trade</strong>
                                    <div class="muted-copy">Record or manage simulated positions on this pair.</div>
                                </div>
                                <button type="button" class="btn-secondary" onclick="switchPage('trade'); if (typeof initTradePage === 'function') initTradePage();">Open Trade →</button>
                            </div>
                        </div>
                    </div>
                </div>
            </div>
        </div>

        <!-- Unified Alerts 2.0 Page (Per-User Watchlist Rules + Personal Alert History) -->
        <div id="alerts" class="page page-shell">
            <div class="card">
                <div class="alerts-v2-topbar">
                    <div>
                        <h2 class="card-title" style="margin-bottom:4px;">My Alerts Workspace</h2>
                        <p class="muted-copy">Every signed-in user owns their own multi-rule watchlist, personal email target, and private alert feed.</p>
                    </div>
                    <div class="alerts-v2-email-bar">
                        <input type="email" id="alertsPersonalEmail" placeholder="your-email@example.com" aria-label="Personal alert email">
                        <button type="button" class="btn-secondary" id="alertsSaveEmailBtn">Save Email</button>
                        <button type="button" class="btn-secondary" id="alertsTestEmailBtn">Test Email</button>
                        <button type="button" class="btn-primary" id="alertsNewRuleBtn">+ New Alert Rule</button>
                    </div>
                </div>
                <div class="inline-banner" id="alertsV2Notice" style="display:none;"></div>
            </div>

            <div class="alerts-v2-grid">
                <div class="card">
                    <div class="panel-toolbar" style="margin-bottom:14px;">
                        <div>
                            <h2 class="card-title" style="margin-bottom:2px;">My Rule Watchlist</h2>
                            <p class="muted-copy">Click any pair to open its detail chart · Edit, Pause/Re-arm, or Delete inline.</p>
                        </div>
                        <span class="mkt-badge mkt-badge-muted" id="alertsV2RuleCount">0 rules</span>
                    </div>
                    <div id="alertsV2RulesList"><div class="loading">Loading your alert rules...</div></div>
                </div>

                <div class="card">
                    <div class="panel-toolbar" style="margin-bottom:14px;">
                        <div>
                            <h2 class="card-title" style="margin-bottom:2px;">My Alert History</h2>
                            <p class="muted-copy">Triggered signals for your account only.</p>
                        </div>
                        <div style="display:flex; gap:6px; flex-wrap:wrap;">
                            <button type="button" class="mkt-pill active" data-inbox-filter="all">All</button>
                            <button type="button" class="mkt-pill" data-inbox-filter="unread">Unread</button>
                            <button type="button" class="btn-secondary app-compact-btn" id="alertsMarkAllReadBtn">Mark All Read</button>
                            <button type="button" class="btn-danger app-compact-btn" id="alertsClearInboxBtn">Clear</button>
                        </div>
                    </div>
                    <div id="alertsV2InboxList" class="alert-list"><div class="loading">Loading alert history...</div></div>
                </div>
            </div>
        </div>

        <!-- Settings Page -->
        <div id="settings" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Settings</div>
                        <div class="page-heading">Control how the workspace behaves</div>
                        <div class="page-subtext">Tune alert sensitivity, email behavior, and monitoring cadence without guessing what each value changes.</div>
                    </div>
                </div>
                <div id="settingsNotice" class="inline-banner" style="display:none;"></div>
                <div id="settingsSummary" class="soft-panel value-strong" style="margin-bottom: 16px;"></div>
                <div class="panel-actions" style="margin-bottom: 16px;">
                    <button class="btn-secondary" style="width:auto;" onclick="applySettingsPreset('balanced')">Balanced</button>
                    <button class="btn-secondary" style="width:auto;" onclick="applySettingsPreset('active')">Active Trader</button>
                    <button class="btn-secondary" style="width:auto;" onclick="applySettingsPreset('quiet')">Quiet Mode</button>
                    <button class="btn-secondary" style="width:auto;" onclick="resetSettingsDefaults()">Reset Defaults</button>
                </div>
                <div class="form-grid-2" style="gap: 20px;">
                    <div class="form-group">
                        <label>Trend Threshold (%)</label>
                        <input type="number" id="trendThreshold" min="0.5" max="10" step="0.5" value="2">
                        <div class="field-hint">Lower values trigger more alerts. Start around 2% unless you want a noisier feed.</div>
                    </div>
                    <div class="form-group">
                        <label>Detection Period (days)</label>
                        <select id="detectionPeriod">
                            <option value="7">7 days</option>
                            <option value="14">14 days</option>
                            <option value="30" selected>30 days</option>
                        </select>
                    </div>
                    <div class="form-group">
                        <label>Check Interval</label>
                        <select id="checkInterval">
                            <option value="300">Every 5 minutes</option>
                            <option value="900" selected>Every 15 minutes</option>
                            <option value="1800">Every 30 minutes</option>
                            <option value="3600">Every hour</option>
                        </select>
                        <div class="field-hint">Shorter intervals react faster but create more checks and more possible notifications.</div>
                    </div>
                    <div class="form-group">
                        <label>Alert Email</label>
                        <input type="email" id="alertEmail" placeholder="your.email@gmail.com">
                        <div class="field-hint">Use an address you can test right now. The test button confirms delivery setup without waiting for a real alert.</div>
                    </div>
                    <div class="form-group">
                        <label style="margin-bottom: 4px;">Alerts Enabled</label>
                        <label style="display:flex; align-items:center; gap: 8px; cursor: pointer;">
                            <input type="checkbox" id="enableAlerts" checked style="width:auto;">
                            <span>Allow monitoring alerts to fire</span>
                        </label>
                        <div class="field-hint">Turn this off if you want to keep the setup intact but pause alert generation.</div>
                    </div>
                    <div class="form-group">
                        <label style="margin-bottom: 4px;">Sound Enabled</label>
                        <label style="display:flex; align-items:center; gap: 8px; cursor: pointer;">
                            <input type="checkbox" id="enableSound" checked style="width:auto;">
                            <span>Play sound when alerts arrive</span>
                        </label>
                        <div class="field-hint">Useful on a desktop monitor wall, but distracting if you already rely on email or visual review.</div>
                    </div>
                </div>
                <div id="globalSettingsActions" class="panel-actions" style="margin-top: 20px;">
                    <button class="btn-primary" id="saveSettingsBtn" style="width: auto; flex: 1;" onclick="saveSettings()">Save Settings</button>
                    <button class="btn-secondary" id="testEmailBtn" style="width: auto; flex: 1;" onclick="testEmail()">Test Email</button>
                </div>
                <div id="globalSettingsReadOnlyHint" class="muted-copy" style="margin-top: 12px;" hidden>Global monitoring settings are managed by workspace administrators.</div>
            </div>

            <!-- Personal Account & Password Card (All Roles) -->
            <div class="card" style="margin-top: 20px;">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">My Account</div>
                        <div class="page-heading">Profile, role &amp; password</div>
                        <div class="page-subtext" id="accountRoleSummary">Loading account permissions...</div>
                    </div>
                </div>
                <div id="accountPasswordNotice" class="inline-banner" style="display:none;"></div>
                <div class="form-grid-2" style="gap: 16px;">
                    <div class="form-group">
                        <label for="currentPasswordInput">Current Password</label>
                        <input type="password" id="currentPasswordInput" placeholder="Enter current password" autocomplete="current-password">
                    </div>
                    <div class="form-group">
                        <label for="newPasswordInput">New Password</label>
                        <input type="password" id="newPasswordInput" placeholder="Minimum 6 characters" autocomplete="new-password">
                    </div>
                </div>
                <div class="panel-actions" style="margin-top: 14px;">
                    <button type="button" class="btn-secondary" id="changeOwnPasswordBtn" style="width: auto;" onclick="submitOwnPasswordChange()">Update Password</button>
                </div>
            </div>

            <!-- Admin Users & Invite Management Card -->
            <div class="card" id="adminAccessCard" style="margin-top: 20px;" hidden>
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Administration</div>
                        <div class="page-heading">Users &amp; single-use invites</div>
                        <div class="page-subtext">Provision team accounts, issue expiring single-use invite links, or adjust roles and account status.</div>
                    </div>
                    <button type="button" class="btn-secondary" style="width: auto;" onclick="refreshAccessManagement()">Refresh</button>
                </div>
                <div id="adminAccessNotice" class="inline-banner" style="display:none;"></div>

                <div class="rbac-admin-grid">
                    <div class="soft-panel">
                        <h3 class="rbac-panel-title">Create Account Directly</h3>
                        <div class="form-grid-2" style="gap: 12px;">
                            <div class="form-group" style="margin:0;">
                                <label for="adminNewUsername">Username</label>
                                <input type="text" id="adminNewUsername" placeholder="Min 3 chars">
                            </div>
                            <div class="form-group" style="margin:0;">
                                <label for="adminNewDisplayName">Display Name</label>
                                <input type="text" id="adminNewDisplayName" placeholder="Optional">
                            </div>
                            <div class="form-group" style="margin:0;">
                                <label for="adminNewPassword">Initial Password</label>
                                <input type="password" id="adminNewPassword" placeholder="Min 6 chars">
                            </div>
                            <div class="form-group" style="margin:0;">
                                <label for="adminNewRole">Role</label>
                                <select id="adminNewRole">
                                    <option value="MEMBER" selected>MEMBER (Alerts &amp; AI)</option>
                                    <option value="VIEWER">VIEWER (Read-Only)</option>
                                    <option value="ADMIN">ADMIN (Full Admin)</option>
                                </select>
                            </div>
                        </div>
                        <button type="button" class="btn-primary" style="margin-top: 12px; width: auto;" onclick="createAdminUser()">Create User</button>
                    </div>

                    <div class="soft-panel">
                        <h3 class="rbac-panel-title">Generate Single-Use Invite Code</h3>
                        <div class="form-grid-2" style="gap: 12px;">
                            <div class="form-group" style="margin:0;">
                                <label for="inviteRoleSelect">Assigned Role</label>
                                <select id="inviteRoleSelect">
                                    <option value="MEMBER" selected>MEMBER</option>
                                    <option value="VIEWER">VIEWER</option>
                                    <option value="ADMIN">ADMIN</option>
                                </select>
                            </div>
                            <div class="form-group" style="margin:0;">
                                <label for="inviteExpirySelect">Expires In</label>
                                <select id="inviteExpirySelect">
                                    <option value="24">24 hours</option>
                                    <option value="72" selected>72 hours</option>
                                    <option value="168">7 days</option>
                                    <option value="720">30 days</option>
                                </select>
                            </div>
                        </div>
                        <div class="form-group" style="margin-top: 12px; margin-bottom: 0;">
                            <label for="inviteNoteInput">Note (optional)</label>
                            <input type="text" id="inviteNoteInput" placeholder="e.g. Analyst account">
                        </div>
                        <button type="button" class="btn-secondary" style="margin-top: 12px; width: auto;" onclick="generateInviteCode()">Generate Invite</button>
                        <div id="generatedInviteBox" class="rbac-invite-reveal" hidden>
                            <div class="muted-copy">Share this one-time code or signup link (shown only once):</div>
                            <div class="rbac-invite-code" id="generatedInviteCode"></div>
                            <div class="panel-actions" style="margin-top: 8px;">
                                <button type="button" class="btn-secondary" style="width: auto;" onclick="copyGeneratedInvite('code')">Copy Code</button>
                                <button type="button" class="btn-secondary" style="width: auto;" onclick="copyGeneratedInvite('link')">Copy Invite Link</button>
                            </div>
                        </div>
                    </div>
                </div>

                <div style="margin-top: 20px;">
                    <h3 class="rbac-panel-title">Users Directory</h3>
                    <div id="adminResetBox" class="soft-panel rbac-reset-box" hidden>
                        <span id="adminResetLabel" class="muted-copy">Reset password</span>
                        <input type="password" id="adminResetPasswordInput" placeholder="New password (min 6 chars)">
                        <button type="button" class="btn-primary" style="width:auto;" onclick="applyAdminPasswordReset()">Apply Reset</button>
                        <button type="button" class="btn-secondary" style="width:auto;" onclick="cancelAdminPasswordReset()">Cancel</button>
                    </div>
                    <div class="table-wrap">
                        <table class="data-table">
                            <thead>
                                <tr>
                                    <th>User</th>
                                    <th>Role</th>
                                    <th>Status</th>
                                    <th>Last Login</th>
                                    <th>Actions</th>
                                </tr>
                            </thead>
                            <tbody id="adminUsersTableBody"></tbody>
                        </table>
                    </div>
                </div>

                <div style="margin-top: 20px;">
                    <h3 class="rbac-panel-title">Recent Invites</h3>
                    <div class="table-wrap">
                        <table class="data-table">
                            <thead>
                                <tr>
                                    <th>Prefix</th>
                                    <th>Role</th>
                                    <th>State</th>
                                    <th>Expires</th>
                                    <th>Redeemed By</th>
                                    <th>Actions</th>
                                </tr>
                            </thead>
                            <tbody id="adminInvitesTableBody"></tbody>
                        </table>
                    </div>
                </div>
            </div>
        </div>

        <!-- 5-Stage Master Pipeline & Arena Page -->
        <div id="masterPipeline" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Master-as-Code · 5-Stage Pipeline</div>
                        <div class="page-heading">Benchmark Trend + Carry Spine &amp; Master Arena</div>
                        <div class="page-subtext">Simulate multi-pair FX &amp; Metals portfolios with NY 5:00 PM aligned bars, mandatory 252-bar warm-up, 10% inertia buffer, Day t+1 Open fills, 3x Wednesday rollover, and explicit Spot vs. Carry P&amp;L attribution.</div>
                    </div>
                </div>

                <div class="mp-stage-ribbon">
                    <div class="mp-stage-step"><strong>Stage 1</strong><span>NY 5pm OHLC + Policy Rates</span></div>
                    <div class="mp-stage-step"><strong>Stage 2</strong><span>Stateless Signal [-1..+1]</span></div>
                    <div class="mp-stage-step"><strong>Stage 3</strong><span>Vol Sizer + 10% Inertia + USD Cap</span></div>
                    <div class="mp-stage-step"><strong>Stage 4</strong><span>t+1 Open Fill + 3x Wed Carry</span></div>
                    <div class="mp-stage-step"><strong>Stage 5</strong><span>USD Ledger (Spot vs. Carry)</span></div>
                </div>

                <div id="mpNotice" class="inline-banner" style="display:none; margin-bottom: 14px;"></div>

                <div class="form-grid-3">
                    <div class="form-group">
                        <label for="mpProfileSelect">Primary Master Profile</label>
                        <select id="mpProfileSelect"></select>
                    </div>
                    <div class="form-group">
                        <label for="mpDays">History Window (calendar days)</label>
                        <input type="number" id="mpDays" min="300" max="3650" step="30" value="1260">
                    </div>
                    <div class="form-group">
                        <label for="mpEquity">Initial Equity (USD)</label>
                        <input type="number" id="mpEquity" min="1000" step="1000" value="100000">
                    </div>
                    <div class="form-group">
                        <label for="mpTargetVol">Portfolio Vol Target (%)</label>
                        <input type="number" id="mpTargetVol" min="1" max="50" step="0.5" value="10">
                    </div>
                    <div class="form-group">
                        <label for="mpClusterCap">Max Net USD Cluster Cap (× Equity)</label>
                        <input type="number" id="mpClusterCap" min="0.5" max="5.0" step="0.1" value="1.5">
                    </div>
                    <div class="form-group">
                        <label for="mpInertiaPct">Rebalance Inertia Buffer (%)</label>
                        <input type="number" id="mpInertiaPct" min="0" max="50" step="1" value="10">
                    </div>
                </div>

                <div style="margin-top: 10px;">
                    <div style="display:flex; justify-content:space-between; align-items:center; gap:8px; margin-bottom:8px; flex-wrap:wrap;">
                        <label style="margin:0;">Portfolio Basket (G10 FX + Spot Metals)</label>
                        <div style="display:flex; gap:8px;">
                            <button type="button" class="app-link-btn" onclick="selectAllMasterPipelinePairs('core')">Core 5 Basket</button>
                            <button type="button" class="app-link-btn" onclick="selectAllMasterPipelinePairs('all')">Select All 9</button>
                        </div>
                    </div>
                    <div class="mkt-cat-pills" id="mpPairPills"></div>
                </div>

                <div class="panel-toolbar" style="margin-top: 16px;">
                    <label class="app-check-chip">
                        <input type="checkbox" id="mpEnableCarry" checked>
                        <span>Include Central-Bank Carry &amp; Broker Financing Markup (1.0%/yr)</span>
                    </label>
                    <div style="display:flex; gap:10px;">
                        <button type="button" class="btn-success" style="width:auto;" id="mpRunBtn" onclick="runMasterPipelineBacktest()">Run 5-Stage Master Arena</button>
                        <button type="button" class="btn-secondary" style="width:auto;" onclick="switchPage('backtest')">Single-Pair Rule Builder →</button>
                    </div>
                </div>
            </div>

            <div id="mpResultsWrap" hidden>
                <div class="card" style="margin-top: 16px;">
                    <h2 class="card-title">Stage 5 Attribution: Spot Trend Alpha vs. Interest-Rate Carry</h2>
                    <div id="mpAttributionKpis" class="mp-kpi-grid"></div>
                    <div class="chart-container" style="height: 340px; margin-top: 16px;">
                        <canvas id="mpAttributionChart"></canvas>
                    </div>
                </div>

                <div class="card" style="margin-top: 16px;">
                    <h2 class="card-title">Master Arena Leaderboard (Identical Aligned Bars &amp; Friction)</h2>
                    <div class="table-wrap">
                        <table class="data-table">
                            <thead>
                                <tr>
                                    <th>Master Strategy Profile</th>
                                    <th>Net Sharpe</th>
                                    <th>Spot Sharpe</th>
                                    <th>CAGR</th>
                                    <th>Max DD</th>
                                    <th>Spot P&amp;L</th>
                                    <th>Carry P&amp;L</th>
                                    <th>Friction</th>
                                    <th>Fills / Inertia Skips</th>
                                </tr>
                            </thead>
                            <tbody id="mpArenaTableBody"></tbody>
                        </table>
                    </div>
                </div>

                <div class="card" style="margin-top: 16px;">
                    <div class="panel-toolbar" style="margin-bottom: 12px;">
                        <div>
                            <h2 class="card-title" style="margin-bottom: 2px;">5-Stage Execution Trace Inspector (Day t Signal → Day t+1 Open Fill)</h2>
                            <p class="muted-copy">Verify zero look-ahead fills, 10% inertia skips, USD cluster caps, and Wednesday 3x swap rollovers.</p>
                        </div>
                        <select id="mpTracePairFilter" style="width: auto; min-width: 160px;"></select>
                    </div>
                    <div class="table-wrap">
                        <table class="data-table">
                            <thead>
                                <tr>
                                    <th>Signal (t) → Fill (t+1)</th>
                                    <th>Pair</th>
                                    <th>S2 Signal</th>
                                    <th>Pair Vol</th>
                                    <th>S3 Target USD</th>
                                    <th>Stage 3 Guard</th>
                                    <th>S4 t+1 Open</th>
                                    <th>Rollover Carry</th>
                                    <th>Daily Spot P&amp;L</th>
                                </tr>
                            </thead>
                            <tbody id="mpTracesTableBody"></tbody>
                        </table>
                    </div>
                </div>
            </div>

            <div class="card" style="margin-top: 16px;">
                <h2 class="card-title">My Recent Saved Arena Runs</h2>
                <div id="mpRecentRunsList"><div class="muted-copy">Loading recent runs...</div></div>
            </div>
        </div>

        <!-- Backtest Page -->
        <div id="backtest" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Backtest</div>
                        <div class="page-heading">Test a rule before you trust it</div>
                        <div class="page-subtext">Run a simple daily-bar backtest, inspect trade outcomes, and review risk metrics in one workflow.</div>
                    </div>
                </div>

                <div id="btNotice" class="inline-banner" style="display:none;"></div>

                <div class="form-grid-2">
                    <div class="form-group">
                        <label>Pair</label>
                        <select id="btPair"></select>
                        <div class="field-hint">This defaults to the asset selected on the overview page.</div>
                    </div>
                    <div class="form-group">
                        <label>History Window (days)</label>
                        <input type="number" id="btDays" min="30" step="1" value="730">
                        <div class="field-hint">Use more history for sturdier stats. Two years is a good baseline for first tests.</div>
                    </div>
                    <div class="form-group">
                        <label>Initial Capital</label>
                        <input type="number" id="btInitialCapital" min="0" step="100" value="10000">
                        <div class="field-hint">This affects the equity curve and drawdown, not whether a signal enters or exits.</div>
                    </div>
                    <div class="form-group">
                        <label style="margin-bottom: 4px;">Multiple Trades</label>
                        <label style="display: flex; align-items: center; gap: 8px; cursor: pointer;">
                            <input type="checkbox" id="btAllowMultiple" checked style="width: auto;">
                            <span>Allow multiple entries</span>
                        </label>
                    </div>
                </div>

                <div id="btGuidance" class="inline-banner inline-banner-info">Tip: start with 2-5 years of data and a simple entry rule before adding exit signals.</div>

                <div class="section-divider">
                    <h3 style="margin-bottom: 10px;">Entry Rule</h3>
                    <div class="form-group">
                        <label>Entry Type</label>
                        <select id="btEntryType"></select>
                    </div>
                    <div id="btEntryParams" style="margin-top: 12px;"></div>
                </div>

                <div class="section-divider">
                    <h3 style="margin-bottom: 10px;">Exit Rules</h3>
                    <div class="form-grid-3">
                        <div class="form-group">
                            <label>Max Holding Days</label>
                            <input type="number" id="btExitMaxDays" min="1" step="1" value="60">
                            <div class="field-hint">Caps stale trades so one position does not dominate the test window.</div>
                        </div>
                        <div class="form-group">
                            <label>Stop Loss (%)</label>
                            <input type="number" id="btExitStopLossPct" min="0" step="0.1" value="5">
                            <div class="field-hint">Keep this tight enough to control downside without stopping out every normal pullback.</div>
                        </div>
                        <div class="form-group">
                            <label>Take Profit (%)</label>
                            <input type="number" id="btExitTakeProfitPct" min="0" step="0.1" value="10">
                            <div class="field-hint">A target larger than the stop usually creates a healthier payoff profile.</div>
                        </div>
                    </div>

                    <div style="margin-top: 10px;">
                        <label style="display: flex; align-items: center; gap: 8px; cursor: pointer;">
                            <input type="checkbox" id="btUseExitSignal" style="width: auto;">
                            <span>Enable exit-by-signal</span>
                        </label>
                        <div id="btExitSignalBlock" style="display:none; margin-top: 10px;">
                            <div class="form-group">
                                <label>Exit Signal Type</label>
                                <select id="btExitSignalType"></select>
                            </div>
                            <div id="btExitSignalParams" style="margin-top: 12px;"></div>
                        </div>
                    </div>
                </div>

                <div id="btError" class="loading" style="display:none; color: #fca5a5; margin-top: 10px;"></div>

                <div class="panel-actions" style="margin-top: 16px;">
                    <button class="btn-success" id="btRunBtn" onclick="runBacktest()">Run Backtest</button>
                    <button class="btn-secondary" onclick="setBacktestPairToSelected()">Use Selected Pair</button>
                </div>
            </div>

            <div class="card" id="btResultsCard" style="display:none; margin-top: 16px;">
                <h2 class="card-title">Results</h2>
                <div id="btSummary" style="display:grid; grid-template-columns: repeat(3, 1fr); gap: 12px;"></div>
                <div id="btTrades" style="margin-top: 14px;"></div>
                <div id="btTradeDetail" class="section-divider">
                    <h3 style="margin-bottom: 10px;">Trade Detail</h3>
                    <div id="btTradeDetailHeader" style="color: #94a3b8; font-size: 13px; margin-bottom: 10px;"></div>
                    <div class="form-grid-3" style="grid-template-columns: 2fr 1fr 1fr; align-items: end; margin-bottom: 10px;">
                        <div style="color: #cbd5e1; font-size: 13px;" id="btTradeDetailTitle"></div>
                        <div class="form-group" style="margin:0;">
                            <label>Chart Scope</label>
                            <select id="btTradeScope" onchange="renderSelectedTradeChart()">
                                <option value="window" selected>Window around trade</option>
                                <option value="full">Whole history</option>
                            </select>
                        </div>
                        <div class="form-group" style="margin:0;">
                            <label>Window Padding (days)</label>
                            <select id="btTradeWindowDays" onchange="renderSelectedTradeChart()">
                                <option value="10">10</option>
                                <option value="20">20</option>
                                <option value="30" selected>30</option>
                                <option value="60">60</option>
                                <option value="90">90</option>
                                <option value="180">180</option>
                            </select>
                        </div>
                    </div>
                    <div style="height: 340px; position: relative;">
                        <canvas id="btTradeChart"></canvas>
                        <div id="btTradeChartEmpty" class="loading" style="display:none; color:#94a3b8; padding: 10px;">Loading signal series...</div>
                    </div>
                </div>
            </div>
        </div>

        <!-- Trade Page (Risk Management) -->
        <div id="trade" class="page page-shell">
            <div class="card">
                <h2 class="card-title">Trade</h2>
                <p class="muted-copy" style="margin-bottom: 12px;">
                    Select an asset to see ATR(14) and daily σ (252d) for risk management.
                </p>
                <div class="field-hint" style="margin-bottom: 14px;">Use this page to size risk first, then log the trade thesis in the diary so entries and exits are reviewable later.</div>

                <div class="form-grid-3">
                    <div class="form-group">
                        <label>Asset</label>
                        <select id="tradeAsset"></select>
                    </div>
                    <div class="form-group">
                        <label>History Window (days)</label>
                        <input type="number" id="tradeDays" min="300" step="10" value="800">
                    </div>
                    <div class="form-group" style="display:flex; align-items:end; gap:10px;">
                        <button class="btn-primary" style="width:auto;" onclick="loadTradeMetrics()">Compute</button>
                        <button class="btn-secondary" style="width:auto;" onclick="tradeUseSelectedPair()">Use Selected Pair</button>
                    </div>
                </div>

                <div id="tradeStatus" class="loading" style="display:none; margin-top: 12px;"></div>

                <div id="tradeMetrics" class="section-divider" style="display:none;">
                    <div class="metric-grid-3">
                        <div class="card card-compact">
                            <h3 style="margin:0 0 6px 0;">ATR(14)</h3>
                            <div id="tradeAtr" style="color:#cbd5e1; font-size: 14px;"></div>
                        </div>
                        <div class="card card-compact">
                            <h3 style="margin:0 0 6px 0;">Daily σ (252d)</h3>
                            <div id="tradeSigma" style="color:#cbd5e1; font-size: 14px;"></div>
                        </div>
                        <div class="card card-compact">
                            <h3 style="margin:0 0 6px 0;">Latest Close</h3>
                            <div id="tradeClose" style="color:#cbd5e1; font-size: 14px;"></div>
                        </div>
                    </div>

                    <div class="form-grid-3" style="margin-top: 14px;">
                        <div class="form-group">
                            <label>Account Equity (USD)</label>
                            <input type="number" id="tradeEquity" min="0" step="100" value="10000">
                        </div>
                        <div class="form-group">
                            <label>Risk per Trade (%)</label>
                            <input type="number" id="tradeRiskPct" min="0" step="0.1" value="1">
                        </div>
                        <div class="form-group">
                            <label>Stop = ATR ×</label>
                            <input type="number" id="tradeAtrMult" min="0.1" step="0.1" value="2">
                        </div>
                    </div>

                    <div class="form-grid-2" style="margin-top: 14px; align-items:end;">
                        <div class="form-group">
                            <label>Daily Risk Limit (%)</label>
                            <input type="number" id="tradeDailyRiskLimitPct" min="0.1" step="0.1" value="3.0">
                        </div>
                        <div class="panel-actions" style="justify-content:flex-end;">
                            <button class="btn-secondary" onclick="computePositionSizing()">Position Size</button>
                            <button class="btn-secondary" onclick="saveTradeRiskLimit()">Save Daily Limit</button>
                            <button class="btn-primary" onclick="refreshTradeRiskSummary()">Refresh Daily Budget</button>
                        </div>
                    </div>

                    <div id="tradeSizing" style="margin-top: 10px; color:#cbd5e1; font-size: 13px;"></div>

                    <div id="tradeRiskSummary" style="margin-top: 14px;"></div>

                    <div class="section-divider" style="margin-top: 18px;">
                        <h3 style="margin: 0 0 8px 0;">Trade Diary</h3>
                        <p class="muted-copy" style="margin-bottom: 12px; font-size: 13px;">
                            Use a popup to log or edit entry and exit reasons. New trades are blocked when today's opened risk exceeds the daily limit.
                        </p>
                        <div class="panel-actions" style="margin-top: 8px;">
                            <button class="btn-success" onclick="openTradeDiaryModal('create')">New Diary Entry</button>
                            <button class="btn-secondary" onclick="openTradeDiaryModal('create', null, true)">New Entry From Latest Sizing</button>
                            <button class="btn-secondary" onclick="loadTradeDiary()">Refresh Diary</button>
                        </div>

                        <div id="tradeDiaryStatus" class="loading" style="display:none; margin-top: 12px;"></div>
                    </div>
                </div>
            </div>

            <div class="card" style="margin-top: 16px;">
                <div class="panel-toolbar" style="margin-bottom: 10px;">
                    <div>
                        <h2 class="card-title" style="margin-bottom: 2px;">Live Master Target Sheet (Stages 1–3 Spine)</h2>
                        <p class="muted-copy">Compare your discretionary paper trades against today's volatility-targeted Master Spine allocations, carry yield, and net-USD cluster headroom.</p>
                    </div>
                    <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap;">
                        <select id="liveTargetProfileSelect" style="width:auto; min-width: 220px;" onchange="if (typeof loadLiveMasterTargets === 'function') loadLiveMasterTargets();"></select>
                        <button type="button" class="btn-secondary app-compact-btn" onclick="if (typeof loadLiveMasterTargets === 'function') loadLiveMasterTargets();">Refresh Targets</button>
                    </div>
                </div>
                <div id="liveMasterClusterSummary" class="mp-cluster-strip"></div>
                <div class="table-wrap" style="margin-top: 12px;">
                    <table class="data-table">
                        <thead>
                            <tr>
                                <th>Pair</th>
                                <th>Close</th>
                                <th>Master Signal</th>
                                <th>Pair Vol</th>
                                <th>Net Carry</th>
                                <th>Target Notional</th>
                                <th>10% Inertia Band</th>
                                <th>My Book vs. Master</th>
                            </tr>
                        </thead>
                        <tbody id="liveMasterTargetsBody">
                            <tr><td colspan="8" class="loading">Loading live Master Spine targets...</td></tr>
                        </tbody>
                    </table>
                </div>
            </div>

            <div class="card" style="margin-top: 16px;">
                <h2 class="card-title">Trade Diary</h2>
                <div id="tradeDiaryList" class="alert-list">
                    <div class="loading">No trade journal entries yet</div>
                </div>
            </div>

            <div id="tradeDiaryModalBackdrop" class="modal-backdrop" style="display:none;" onclick="handleTradeDiaryModalBackdrop(event)">
                <div class="modal" style="max-width: 920px;" onclick="event.stopPropagation()">
                    <div class="modal-header" style="display:flex; justify-content:space-between; align-items:flex-start; gap:12px;">
                        <div>
                            <div class="modal-title" id="tradeDiaryModalTitle">Trade Diary Entry</div>
                            <div id="tradeDiaryModalSubtitle" style="color:#94a3b8; font-size: 13px; margin-top: 4px;"></div>
                        </div>
                        <button class="btn-secondary" style="width:auto;" onclick="closeTradeDiaryModal()">Close</button>
                    </div>
                    <div class="modal-body">
                        <div id="tradeDiaryModalStatus" class="loading" style="display:none; margin-bottom: 12px;"></div>
                        <div id="tradeDiaryModalHint" class="inline-banner inline-banner-info">Write the setup, invalidation, and what would make you exit early. This becomes useful only if it is specific.</div>
                        <div id="tradeDiaryModalContext" class="soft-panel value-strong" style="display:none; margin-bottom: 12px;"></div>
                        <div id="tradeDiaryModalBaseFields" class="form-grid-4">
                            <div class="form-group">
                                <label>Asset</label>
                                <select id="tradeDiaryAsset"></select>
                                <div class="field-hint">Match the instrument you actually traded so risk summaries stay accurate.</div>
                            </div>
                            <div class="form-group">
                                <label>Side</label>
                                <select id="tradeDiarySide">
                                    <option value="long" selected>Long</option>
                                    <option value="short">Short</option>
                                </select>
                                <div class="field-hint">The stop guidance changes with trade direction.</div>
                            </div>
                            <div class="form-group">
                                <label>Entry Price</label>
                                <input type="number" id="tradeDiaryEntryPrice" min="0" step="0.0001">
                                <div class="field-hint">Use the planned fill or actual average fill, not a rounded headline price.</div>
                            </div>
                            <div class="form-group">
                                <label>Stop Price</label>
                                <input type="number" id="tradeDiaryStopPrice" min="0" step="0.0001">
                                <div class="field-hint">This should define the invalidation level, not where you hope to re-enter.</div>
                            </div>
                        </div>
                        <div class="form-grid-2" style="margin-top: 12px; align-items:end;">
                            <div class="form-group" style="margin:0;">
                                <label>Quantity</label>
                                <input type="number" id="tradeDiaryQuantity" min="0" step="0.0001">
                                <div class="field-hint">Quantity drives risk dollars directly. Double-check contract size and decimals.</div>
                            </div>
                            <div class="panel-actions" style="justify-content:flex-end;">
                                <button class="btn-secondary" style="width:auto;" id="tradeDiaryModalFillBtn" onclick="applyTradeSizingToDiary()">Use Latest Sizing</button>
                            </div>
                        </div>
                        <div class="form-grid-2" style="margin-top: 12px;">
                            <div class="form-group">
                                <label>Why Enter?</label>
                                <textarea id="tradeDiaryEntryReason" rows="5" placeholder="Document the setup, trigger, invalidation, and what you expect."></textarea>
                                <div class="field-hint">A useful note says what you saw, why now, and what would prove you wrong.</div>
                            </div>
                            <div class="form-group">
                                <label>Notes</label>
                                <textarea id="tradeDiaryNotes" rows="5" placeholder="Checklist, catalyst, emotion, mistakes, execution notes."></textarea>
                                <div class="field-hint">Keep this for execution details, catalysts, or process mistakes you want to review later.</div>
                            </div>
                        </div>
                        <div id="tradeDiaryModalCloseFields" style="display:none; grid-template-columns: 1fr 1fr; gap: 16px; margin-top: 12px;">
                            <div class="form-group">
                                <label>Close Price</label>
                                <input type="number" id="tradeDiaryClosePrice" min="0" step="0.0001" placeholder="Optional unless you want realized P/L saved">
                            </div>
                            <div class="form-group">
                                <label>Why Close?</label>
                                <textarea id="tradeDiaryCloseReason" rows="5" placeholder="What changed? Why are you exiting? What did you learn?"></textarea>
                            </div>
                        </div>
                    </div>
                    <div class="modal-actions">
                        <button class="btn-secondary" style="width:auto;" onclick="closeTradeDiaryModal()">Cancel</button>
                        <button class="btn-primary" style="width:auto;" id="tradeDiaryModalSaveBtn" onclick="saveTradeDiaryModal()">Save</button>
                    </div>
                </div>
            </div>
        </div>

        <!-- Forecast Page (DL - Optional) -->
        <div id="forecast" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Forecast</div>
                        <div class="page-heading">Review the latest model output</div>
                        <div class="page-subtext">Load the most recent forecast for an asset, inspect the chart, and open the raw response only when you need full detail.</div>
                    </div>
                </div>
                <div id="forecastNotice" class="inline-banner" style="display:none;"></div>
                <div class="form-grid-2" style="grid-template-columns: 1fr 2fr; align-items:end; margin-bottom: 10px;">
                    <div class="form-group" style="margin:0;">
                        <label>Asset</label>
                        <select id="dlForecastAsset"></select>
                        <div class="field-hint">Use the selected pair from overview when you want the forecast to match the main chart context.</div>
                    </div>
                    <div class="panel-actions">
                        <button class="btn-primary" style="width:auto;" onclick="loadLatestForecast()">Load</button>
                        <button class="btn-secondary" style="width:auto;" onclick="forecastUseSelectedPair()">Use Selected Pair</button>
                    </div>
                </div>
                <div id="dlForecastMeta" class="soft-panel label-lite" style="margin-bottom: 10px;"></div>
                <div style="height: 320px; position: relative;">
                    <canvas id="dlForecastChart"></canvas>
                    <div id="dlForecastStatus" class="loading" style="display:none;">Loading forecast...</div>
                    <div id="dlForecastEmpty" class="loading" style="display:none;">No forecast data available</div>
                </div>

                <div class="section-divider">
                    <h3 style="margin: 0 0 8px 0;">Raw Response</h3>
                    <pre id="dlForecastContent" class="code-panel"></pre>
                </div>
            </div>
        </div>

        <!-- Deep Learning Trigger Page -->
        <div id="deepLearning" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Deep Learning</div>
                        <div class="page-heading">Run ingest and training with fewer steps</div>
                        <div class="page-subtext">Set the asset and time horizon once, then run ingest, training, or both from a single control panel.</div>
                    </div>
                </div>
                <div id="deepLearningNotice" class="inline-banner inline-banner-info">Tip: use shorter horizons for quick checks and longer horizons only when you need a full forecast run.</div>

                <div class="form-grid-3">
                    <div class="form-group">
                        <label>Asset</label>
                        <select id="dlAsset"></select>
                        <div class="field-hint">Choose the asset you want the next run to target.</div>
                    </div>
                    <div class="form-group">
                        <label>Ingest Years</label>
                        <input type="number" id="dlYears" min="1" step="1" value="30">
                        <div class="field-hint">More years adds context, but also increases ingest time.</div>
                    </div>
                    <div class="form-group">
                        <label>Model</label>
                        <select id="dlModel">
                            <option value="gru" selected>GRU</option>
                            <option value="lstm">LSTM</option>
                        </select>
                    </div>
                    <div class="form-group">
                        <label>Lookback Days</label>
                        <input type="number" id="dlLookbackDays" min="10" step="1" value="120">
                        <div class="field-hint">This is the historical window each training example sees.</div>
                    </div>
                    <div class="form-group">
                        <label>Horizon Days</label>
                        <input type="number" id="dlHorizonDays" min="7" step="1" value="365">
                        <div class="field-hint">Shorter horizons finish faster and are easier to sanity-check.</div>
                    </div>
                </div>

                <div class="panel-actions" style="margin-top: 16px;">
                    <button class="btn-secondary" onclick="runDLIngest()">Run Ingest</button>
                    <button class="btn-success" onclick="runDLTrain()">Run Train</button>
                    <button class="btn-primary" onclick="runDLIngestAndTrain()">Ingest + Train</button>
                    <button class="btn-secondary" onclick="switchPage('forecast', event); loadLatestForecast();">View Latest Forecast</button>
                </div>

                <div id="dlJobStatus" class="loading" style="display:none; margin-top: 12px;"></div>
            </div>
        </div>

        <!-- Knowledge & RAG Documents Page -->
        <div id="knowledge" class="page page-shell">
            <div class="card">
                <div class="page-intro">
                    <div class="page-intro-copy">
                        <div class="page-eyebrow">Knowledge Base &amp; RAG</div>
                        <div class="page-heading">Manage documents for Ask Currency Analyzer</div>
                        <div class="page-subtext">Upload Markdown (.md) or plain text (.txt) runbooks, guides, and strategy cards to Google Cloud Storage or sync existing bucket objects into PostgreSQL pgvector.</div>
                    </div>
                    <div class="summary-card">
                        <div class="summary-card-title">Storage &amp; Index Target</div>
                        <div class="summary-row">
                            <span>Provider</span>
                            <strong id="ragStorageProvider">—</strong>
                        </div>
                        <div class="summary-row">
                            <span>Bucket</span>
                            <strong id="ragStorageBucket">—</strong>
                        </div>
                        <div class="summary-row">
                            <span>Vector Engine</span>
                            <strong id="ragVectorStatus">—</strong>
                        </div>
                    </div>
                </div>

                <div id="knowledgeNotice" class="inline-banner" style="display:none; margin-bottom: 14px;"></div>

                <div class="rag-actions-grid">
                    <div class="rag-subpanel">
                        <div class="rag-subpanel-title">Upload Document</div>
                        <div class="rag-file-picker">
                            <input type="file" id="ragUploadFile" accept=".md,.markdown,.txt,text/markdown,text/plain" style="display:none;" onchange="handleRagFileSelection()">
                            <button type="button" class="btn-secondary" style="width:auto;" onclick="document.getElementById('ragUploadFile').click()">Choose File</button>
                            <span id="ragUploadFileName" class="rag-file-picker-name">No file chosen</span>
                        </div>
                        <input type="text" id="ragUploadTitle" maxlength="200" placeholder="Optional document title (auto-detected if blank)">
                        <div class="panel-actions" style="justify-content: space-between;">
                            <span class="field-hint" id="ragMaxSizeHint" style="margin:0;">Max 5 MB (.md, .txt)</span>
                            <button type="button" class="btn-primary" style="width:auto;" id="ragUploadBtn" onclick="uploadRagDocument()">Upload &amp; Index</button>
                        </div>
                    </div>

                    <div class="rag-subpanel">
                        <div class="rag-subpanel-title">Sync Bucket &amp; Refresh</div>
                        <div class="form-group" style="margin:0;">
                            <label for="ragSyncPrefix">Bucket Prefix</label>
                            <input type="text" id="ragSyncPrefix" placeholder="e.g. knowledge or knowledge/scenarios">
                            <div class="field-hint">Imports new or updated .md and .txt files from GCS.</div>
                        </div>
                        <div class="panel-actions" style="margin-top: auto;">
                            <button type="button" class="btn-primary" style="width:auto;" id="ragSyncBtn" onclick="syncRagFromStorage()">Sync from GCS</button>
                            <button type="button" class="btn-secondary" style="width:auto;" id="ragRefreshBtn" onclick="loadRagDocuments({ manual: true })">Refresh List</button>
                        </div>
                    </div>
                </div>
            </div>

            <div class="card" style="margin-top: 16px;">
                <div class="panel-toolbar" style="margin-bottom: 12px;">
                    <h2 class="card-title" style="margin:0;">Indexed Documents</h2>
                    <span id="ragDocumentCount" class="status-pill status-pill-muted">0 documents</span>
                </div>
                <div class="rag-toolbar">
                    <input type="text" id="ragFilterQuery" placeholder="Filter by title, filename, or path..." oninput="handleRagFilterChange()">
                    <select id="ragFilterFolder" onchange="handleRagFilterChange()" aria-label="Filter by folder">
                        <option value="all">All folders</option>
                    </select>
                </div>
                <div id="ragDocumentsList">
                    <div class="loading">Loading documents...</div>
                </div>
                <div id="ragPagination" class="rag-pagination" style="display:none;"></div>
            </div>

            <div class="card" style="margin-top: 16px;">
                <h2 class="card-title">Test RAG Retrieval</h2>
                <p class="muted-copy" style="margin-bottom: 12px;">Preview the top chunks matched in PostgreSQL pgvector before asking the AI assistant.</p>
                <div class="panel-actions" style="align-items: center;">
                    <input type="text" id="ragSearchQuery" placeholder="Ask a question or enter keywords..." style="flex: 1; margin: 0;" onkeydown="if (event.key === 'Enter') { event.preventDefault(); searchRagChunks(); }">
                    <button type="button" class="btn-primary" style="width:auto;" id="ragSearchBtn" onclick="searchRagChunks()">Search Chunks</button>
                </div>
                <div id="ragSearchResults" style="margin-top: 12px;"></div>
            </div>
        </div>
    `;
}

async function refreshData() {
    if (refreshInFlight) return;

    refreshInFlight = true;
    setRefreshButtonState(true);
    updateWorkspaceSummary({ message: 'Refreshing market data...', tone: 'info' });

    try {
        // Load quotes first so a stale/invalid saved pair is replaced before chart loading.
        const liveResult = await Promise.allSettled([fetchLiveRates()]);
        const remainingResults = await Promise.allSettled([
            fetchHistoricalData(),
            typeof refreshAlertsV2 === 'function' ? refreshAlertsV2() : fetchAlerts(),
            updateMonitoringStatus()
        ]);
        const results = [...liveResult, ...remainingResults];

        renderRates();

        btAvailablePairs = Object.keys(liveRates || {}).sort();

        try {
            if (typeof initTradePage === 'function') initTradePage();
        } catch (_) {
            // ignore
        }

        populateAssetSelectors();
        lastRefreshAt = new Date();

        const failedCount = results.filter(result => result.status === 'rejected').length;
        updateWorkspaceSummary({
            message: failedCount ? `Refreshed with ${failedCount} issue${failedCount === 1 ? '' : 's'}` : 'Data loaded',
            tone: failedCount ? 'warning' : 'success'
        });
    } finally {
        refreshInFlight = false;
        setRefreshButtonState(false);
    }
}

async function refreshDashboardNow() {
    await refreshData();
    showToast('Dashboard refreshed', 'success');
}

window.handleDashboardPageChange = function handleDashboardPageChange(page) {
    writeDashboardState({ activePage: page });
    if (page === 'masterPipeline' && typeof initMasterPipelinePage === 'function') {
        initMasterPipelinePage();
    }
    if (page === 'trade' && typeof initTradePage === 'function') {
        initTradePage();
    }
    if (page === 'knowledge' && typeof initKnowledgePage === 'function') {
        initKnowledgePage();
    }
    if (page === 'alerts' && typeof refreshAlertsV2 === 'function') {
        refreshAlertsV2();
    }
    if (page === 'overview' && typeof renderMarketsShell === 'function') {
        renderMarketsShell();
    }
    if (page === 'settings' && typeof refreshAccessManagement === 'function') {
        refreshAccessManagement();
    }
};

function populateAssetSelectors() {
    const options = getAvailablePairs();

    function fill(selectId, currentValue) {
        const el = document.getElementById(selectId);
        if (!el) return;
        const prev = currentValue || el.value;
        el.innerHTML = '';

        for (const pair of options) {
            const opt = document.createElement('option');
            opt.value = pair;
            opt.textContent = pair;
            el.appendChild(opt);
        }

        if ([...el.options].some(o => o.value === prev)) {
            el.value = prev;
            return;
        }

        const desired = String(window.selectedPair || 'GOLD/USD');
        if ([...el.options].some(o => o.value === desired)) {
            el.value = desired;
        }
    }

    fill('dlAsset');
    fill('dlForecastAsset');
}

const LIVE_RATE_SOCKET_PATH = '/ws/live-rates';
const LIVE_RATE_SOCKET_RETRY_MS = 2000;
const LIVE_RATE_SOCKET_RETRY_MAX_MS = 30000;
let liveRateSocket = null;
let liveRateSocketAttempt = 0;
let liveRateSocketRetryTimer = null;
let liveRateSocketState = 'connecting';
let liveRateStreamSource = 'poll';
let liveRateLastMessageAt = null;

function formatLiveRateClock(value) {
    if (!(value instanceof Date) || Number.isNaN(value.getTime())) {
        return '';
    }
    return value.toLocaleTimeString('en-US', {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit'
    });
}

function updateLiveRateStatusBadge() {
    let dotClass = 'mkt-live-dot-connecting';
    let label = 'Connecting WS…';
    if (liveRateSocketState === 'open') {
        if (liveRateStreamSource === 'tiingo') {
            dotClass = 'mkt-live-dot-live';
            label = 'Live · Tiingo';
        } else {
            dotClass = 'mkt-live-dot-poll';
            label = 'WS · Yahoo Poll';
        }
    } else if (liveRateSocketState === 'reconnecting') {
        dotClass = 'mkt-live-dot-reconnecting';
        label = 'WS Reconnecting…';
    }
    const clock = formatLiveRateClock(liveRateLastMessageAt);
    const timeText = clock ? `Updated ${clock}` : '';

    ['mktLiveStatus', 'detailLiveStatus'].forEach(id => {
        const container = document.getElementById(id);
        if (!container) return;
        const dotEl = container.querySelector('.mkt-live-dot');
        const labelEl = container.querySelector('.mkt-live-label');
        const timeEl = container.querySelector('.mkt-live-time');
        if (dotEl) dotEl.className = `mkt-live-dot ${dotClass}`;
        if (labelEl) labelEl.textContent = label;
        if (timeEl) {
            timeEl.textContent = timeText;
            timeEl.hidden = !timeText;
        }
    });
}

function liveRateSocketIsOpen() {
    return !!liveRateSocket && liveRateSocket.readyState === WebSocket.OPEN;
}

function randomUnitFraction() {
    if (window.crypto && typeof window.crypto.getRandomValues === 'function') {
        const buf = new Uint32Array(1);
        window.crypto.getRandomValues(buf);
        return buf[0] / 4294967296;
    }
    return 0.5;
}

function scheduleLiveRateSocketRetry() {
    if (liveRateSocketRetryTimer) {
        window.clearTimeout(liveRateSocketRetryTimer);
    }
    const exponent = Math.min(liveRateSocketAttempt, 4);
    const baseDelay = Math.min(LIVE_RATE_SOCKET_RETRY_MAX_MS, LIVE_RATE_SOCKET_RETRY_MS * (2 ** exponent));
    const jittered = Math.round(baseDelay * (0.7 + randomUnitFraction() * 0.6));
    const delay = Math.max(500, Math.min(LIVE_RATE_SOCKET_RETRY_MAX_MS, jittered));
    liveRateSocketAttempt += 1;
    liveRateSocketRetryTimer = window.setTimeout(connectLiveRateSocket, delay);
}

function connectLiveRateSocket() {
    if (liveRateSocket && (liveRateSocket.readyState === WebSocket.OPEN || liveRateSocket.readyState === WebSocket.CONNECTING)) {
        return;
    }
    if (typeof WebSocket !== 'function') {
        return;
    }
    liveRateSocketState = liveRateSocketAttempt > 0 ? 'reconnecting' : 'connecting';
    updateLiveRateStatusBadge();
    const scheme = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    let socket;
    try {
        socket = new WebSocket(scheme + '//' + window.location.host + LIVE_RATE_SOCKET_PATH);
    } catch (error) {
        liveRateSocketState = 'reconnecting';
        updateLiveRateStatusBadge();
        scheduleLiveRateSocketRetry();
        return;
    }
    // No subscribe frame: a missing subscription receives the same pairs as GET /api/live-rates.
    liveRateSocket = socket;
    socket.onopen = function () {
        liveRateSocketAttempt = 0;
        liveRateSocketState = 'open';
        updateLiveRateStatusBadge();
    };
    socket.onmessage = function (event) {
        applyLiveRateSocketMessage(event.data);
    };
    socket.onerror = function () {
        console.warn('Live-rate WebSocket error');
    };
    socket.onclose = function () {
        if (liveRateSocket !== socket && liveRateSocket !== null) {
            return;
        }
        if (liveRateSocket === socket) {
            liveRateSocket = null;
        }
        liveRateSocketState = 'reconnecting';
        updateLiveRateStatusBadge();
        fetchLiveRates();
        scheduleLiveRateSocketRetry();
    };
}

function isLiveRatePairName(pair) {
    return typeof pair === 'string' && /^[A-Z0-9]{2,16}\/[A-Z]{3}$/.test(pair);
}

function normalizeLiveRateQuotes(rates) {
    return Object.fromEntries(
        Object.entries(rates).filter(([pair, quote]) =>
            isLiveRatePairName(pair) &&
            quote &&
            Number.isFinite(Number(quote.rate)) &&
            Number.isFinite(Number(quote.change)) &&
            Number.isFinite(Number(quote.changePercent))
        ).map(([pair, quote]) => [
            pair,
            {
                rate: Number(quote.rate),
                change: Number(quote.change),
                changePercent: Number(quote.changePercent)
            }
        ])
    );
}

// Existing keys are copied. A name from the socket is only compared, never used as a property name.
function quotesWithoutRemoved(current, removedNames) {
    const names = Array.isArray(removedNames) ? removedNames : [];
    return Object.fromEntries(
        Object.entries(current).filter(([pair]) => !names.includes(pair))
    );
}

function finishLiveRateView() {
    window.liveRates = liveRates;

    if (Object.keys(liveRates).length === 0) {
        updateWorkspaceSummary({ message: 'Live rates unavailable', tone: 'warning' });
        renderRates();
        paintSelectedPairQuote();
        return;
    }

    if (!liveRates[selectedPair]) {
        const fallbackPair = Object.keys(liveRates)[0];
        if (fallbackPair) {
            selectedPair = fallbackPair;
            writeDashboardState({ selectedPair });
        }
    }

    const selectedPairEl = document.getElementById('selectedPair');
    if (selectedPairEl) {
        selectedPairEl.textContent = selectedPair;
    }

    updateWorkspaceSummary();
    renderRates();
    paintSelectedPairQuote();
}

function paintSelectedPairQuote() {
    const spotEl = document.getElementById('detailSpotPrice');
    const chgEl = document.getElementById('detailChangeText');
    if (!spotEl && !chgEl) {
        return;
    }
    const quote = liveRates[selectedPair];
    if (!quote) {
        if (spotEl) spotEl.textContent = '\u2014';
        if (chgEl) {
            chgEl.textContent = '\u2014';
            chgEl.className = 'mkt-stat-val';
        }
        return;
    }
    if (spotEl) {
        spotEl.textContent = typeof formatRate === 'function'
            ? formatRate(quote.rate, selectedPair)
            : quote.rate.toFixed(4);
    }
    if (chgEl) {
        const changeText = typeof formatSignedChange === 'function'
            ? formatSignedChange(quote.change, selectedPair)
            : (quote.change > 0 ? '+' : '') + quote.change.toFixed(4);
        const pctText = typeof formatPct === 'function'
            ? formatPct(quote.changePercent)
            : quote.changePercent.toFixed(2) + '%';
        chgEl.textContent = changeText + ' (' + pctText + ')';
        chgEl.className = 'mkt-stat-val ' + (quote.change >= 0 ? 'positive' : 'negative');
    }
}

function applyLiveRateSocketMessage(raw) {
    let payload;
    try {
        payload = JSON.parse(typeof raw === 'string' ? raw : '');
    } catch (error) {
        return;
    }
    if (!payload || payload.type === 'error') {
        return;
    }
    if (payload.type === 'alert') {
        if (typeof refreshAlertsV2 === 'function') {
            refreshAlertsV2();
        }
        return;
    }
    if (payload.source === 'tiingo' || payload.source === 'poll') {
        liveRateStreamSource = payload.source;
    }
    if (payload.type === 'status') {
        updateLiveRateStatusBadge();
        return;
    }
    if (!payload.rates || typeof payload.rates !== 'object' || Array.isArray(payload.rates)) {
        return;
    }
    const normalized = normalizeLiveRateQuotes(payload.rates);
    if (payload.type === 'snapshot') {
        liveRates = normalized;
        window.liveRates = liveRates;
        window.liveRateTicks = {};
        liveRateLastMessageAt = new Date();
        updateLiveRateStatusBadge();
        finishLiveRateView();
        return;
    }
    if (payload.type !== 'update') {
        return;
    }

    const now = Date.now();
    const prevTicks = window.liveRateTicks && typeof window.liveRateTicks === 'object' ? window.liveRateTicks : {};
    const mergedTicks = {};
    for (const [pair, tick] of Object.entries(prevTicks)) {
        if (tick && (now - tick.at) < 1200) {
            mergedTicks[pair] = tick;
        }
    }

    const changedPairs = [];
    let keysChanged = Array.isArray(payload.removed) && payload.removed.length > 0;
    for (const [pair, nextQuote] of Object.entries(normalized)) {
        const prevQuote = liveRates[pair];
        if (!prevQuote) {
            keysChanged = true;
            changedPairs.push(pair);
            continue;
        }
        if (nextQuote.rate !== prevQuote.rate) {
            mergedTicks[pair] = { dir: nextQuote.rate > prevQuote.rate ? 'up' : 'down', at: now };
            changedPairs.push(pair);
        } else if (nextQuote.change !== prevQuote.change || nextQuote.changePercent !== prevQuote.changePercent) {
            changedPairs.push(pair);
        }
    }

    window.liveRateTicks = mergedTicks;
    liveRates = quotesWithoutRemoved({ ...liveRates, ...normalized }, payload.removed);
    window.liveRates = liveRates;
    liveRateLastMessageAt = new Date();
    updateLiveRateStatusBadge();

    if (!keysChanged && typeof patchMarketsLiveQuotes === 'function' && patchMarketsLiveQuotes(changedPairs)) {
        const selectedPairEl = document.getElementById('selectedPair');
        if (selectedPairEl) {
            selectedPairEl.textContent = selectedPair;
        }
        updateWorkspaceSummary();
        return;
    }
    finishLiveRateView();
}

// REST fills the numbers only while the socket is down. An open socket paints the push.
async function fetchLiveRates() {
    const socketWasOpen = liveRateSocketIsOpen();
    const rates = await fetchAPI('/api/live-rates');
    if (socketWasOpen && liveRateSocketIsOpen()) {
        return;
    }
    applyRestLiveRates(rates);
}

function applyRestLiveRates(rates) {
    if (!rates || typeof rates !== 'object' || Array.isArray(rates) || rates.success === false) {
        liveRates = {};
        finishLiveRateView();
        return;
    }
    liveRates = normalizeLiveRateQuotes(rates);
    finishLiveRateView();
}

function renderRates() {
    if (typeof renderMarketsShell === 'function') {
        renderMarketsShell();
    }
    const grid = document.getElementById('ratesGrid');
    if (!grid) return;
    const pairs = Object.keys(liveRates);

    if (pairs.length === 0) {
        grid.innerHTML = '<div class="loading">No data available</div>';
        return;
    }

    grid.innerHTML = pairs.map(pair => {
        const data = liveRates[pair];
        const isPositive = data.change >= 0;
        const isSelected = pair === selectedPair;

        return `
            <div class="rate-card ${isSelected ? 'selected' : ''}" onclick="selectPair('${pair}')">
                <div class="rate-pair">${pair}</div>
                <div class="rate-value">${data.rate.toFixed(4)}</div>
                <div class="rate-change ${isPositive ? 'positive' : 'negative'}">
                    ${isPositive ? '+' : ''}${data.change.toFixed(4)} (${isPositive ? '+' : ''}${data.changePercent.toFixed(2)}%)
                </div>
            </div>
        `;
    }).join('');
}

async function selectPair(pair) {
    selectedPair = pair;
    window.selectedPair = pair;
    const selectedPairEl = document.getElementById('selectedPair');
    if (selectedPairEl) selectedPairEl.textContent = pair;
    writeDashboardState({ selectedPair: pair });
    updateWorkspaceSummary();
    renderRates();
    await fetchHistoricalData();
}

function supportedBacktestTypes(conditions) {
    const allow = new Set(['long_term_uptrend', 'percentage_change', 'moving_average', 'price_level']);
    const out = [];
    for (const k of Object.keys(conditions || {})) {
        if (allow.has(k)) out.push(k);
    }
    const pref = ['long_term_uptrend', 'percentage_change', 'moving_average', 'price_level'];
    out.sort((a, b) => pref.indexOf(a) - pref.indexOf(b));
    return out;
}

function renderBacktestPairOptions() {
    const el = document.getElementById('btPair');
    if (!el) return;
    const pairs = (btAvailablePairs && btAvailablePairs.length) ? btAvailablePairs : [selectedPair];
    const current = el.value || selectedPair;
    el.innerHTML = pairs.map(p => `<option value="${p}" ${p === current ? 'selected' : ''}>${p}</option>`).join('');
    if (!el.value && selectedPair) el.value = selectedPair;
}

function renderBacktestTypeOptions() {
    const entryEl = document.getElementById('btEntryType');
    const exitEl = document.getElementById('btExitSignalType');
    if (!entryEl || !exitEl || !btConditions) return;

    const types = supportedBacktestTypes(btConditions);
    const toOpt = (t) => {
        const name = btConditions[t] && btConditions[t].name ? btConditions[t].name : t;
        return `<option value="${t}">${name}</option>`;
    };

    entryEl.innerHTML = types.map(toOpt).join('');
    exitEl.innerHTML = types.map(toOpt).join('');

    // Defaults
    if (types.includes('long_term_uptrend')) entryEl.value = 'long_term_uptrend';
    else if (types.length) entryEl.value = types[0];

    if (types.includes('moving_average')) exitEl.value = 'moving_average';
    else if (types.length) exitEl.value = types[0];

    entryEl.onchange = () => renderBacktestParamInputs('btEntryParams', entryEl.value, 'bt-entry');
    exitEl.onchange = () => renderBacktestParamInputs('btExitSignalParams', exitEl.value, 'bt-exit-signal');
}

function renderBacktestParamInputs(containerId, typeKey, prefix) {
    const container = document.getElementById(containerId);
    if (!container || !btConditions) return;
    const cfg = btConditions[typeKey] || { parameters: {} };
    const params = cfg.parameters || {};
    const entries = Object.entries(params);
    if (!entries.length) {
        container.innerHTML = '';
        return;
    }

    container.innerHTML = entries.map(([paramName, paramConfig]) => {
        const label = `${paramName.replace(/_/g, ' ')}${paramConfig.unit ? ' (' + paramConfig.unit + ')' : ''}`;
        const id = `${prefix}-${paramName}`;
        const def = (paramConfig && paramConfig.default !== undefined) ? paramConfig.default : '';

        if (paramConfig.type === 'boolean') {
            const checked = def ? 'checked' : '';
            return `
                <div class="form-group" style="margin-bottom: 12px;">
                    <label style="margin-bottom: 4px; font-size: 13px;">${label}</label>
                    <label style="display:flex; align-items:center; gap: 8px; cursor: pointer;">
                        <input type="checkbox" id="${id}" ${checked} style="width:auto;">
                        <span>Enabled</span>
                    </label>
                </div>
            `;
        }

        if (paramConfig.type === 'select') {
            const opts = (paramConfig.options || []).map(opt => {
                const sel = (opt === def) ? 'selected' : '';
                return `<option value="${opt}" ${sel}>${opt}</option>`;
            }).join('');
            return `
                <div class="form-group" style="margin-bottom: 12px;">
                    <label style="margin-bottom: 4px; font-size: 13px;">${label}</label>
                    <select id="${id}" style="width: 100%; padding: 8px; background: #1e293b; border: 1px solid #334155; border-radius: 6px; color: #f1f5f9;">
                        ${opts}
                    </select>
                </div>
            `;
        }

        const min = (paramConfig.min !== undefined) ? paramConfig.min : 0;
        const max = (paramConfig.max !== undefined) ? paramConfig.max : 999999;
        const step = (paramConfig.step !== undefined) ? paramConfig.step : 0.1;
        return `
            <div class="form-group" style="margin-bottom: 12px;">
                <label style="margin-bottom: 4px; font-size: 13px;">${label}</label>
                <input type="number" id="${id}" min="${min}" max="${max}" step="${step}" value="${def}" placeholder="Default: ${def}">
            </div>
        `;
    }).join('');
}

function initBacktestControls() {
    const useExit = document.getElementById('btUseExitSignal');
    const block = document.getElementById('btExitSignalBlock');
    if (useExit && block) {
        useExit.onchange = () => {
            block.style.display = useExit.checked ? 'block' : 'none';
        };
    }

    renderBacktestPairOptions();
    renderBacktestTypeOptions();
    const entryType = document.getElementById('btEntryType');
    const exitType = document.getElementById('btExitSignalType');
    if (entryType) renderBacktestParamInputs('btEntryParams', entryType.value, 'bt-entry');
    if (exitType) renderBacktestParamInputs('btExitSignalParams', exitType.value, 'bt-exit-signal');

    const guidanceIds = ['btDays', 'btInitialCapital', 'btExitStopLossPct', 'btExitTakeProfitPct'];
    for (const id of guidanceIds) {
        const el = document.getElementById(id);
        if (!el || el.dataset.guidanceBound === '1') continue;
        el.dataset.guidanceBound = '1';
        el.addEventListener('input', updateBacktestGuidance);
        el.addEventListener('change', updateBacktestGuidance);
    }

    updateBacktestGuidance();
}

function setBacktestPairToSelected() {
    const el = document.getElementById('btPair');
    if (!el) return;
    el.value = selectedPair;
    showToast('Backtest pair set to selected pair', 'success');
}

function btShowError(msg) {
    const el = document.getElementById('btError');
    if (!el) return;
    el.textContent = msg || '';
    el.style.display = msg ? 'block' : 'none';
    setInlineBanner('btNotice', msg || '', msg ? 'error' : 'info');
}

function btSetRunning(running) {
    const btn = document.getElementById('btRunBtn');
    if (!btn) return;
    btn.disabled = !!running;
    btn.textContent = running ? 'Running...' : 'Run Backtest';
}

async function fetchHistoricalOHLCFor(pair, days) {
    try {
        const encodedPair = encodeURIComponent(pair);
        const d = Number(days);
        if (!pair || !Number.isFinite(d) || d <= 0) return [];
        const result = await fetchAPI(`/api/historical-ohlc?pair=${encodedPair}&days=${d}`);
        if (!Array.isArray(result)) return [];
        return result.filter(item =>
            item && item.date &&
            (
                (item.open !== undefined && item.high !== undefined && item.low !== undefined && item.close !== undefined) ||
                item.rate !== undefined
            )
        ).map(item => {
            const rate = Number(item.rate);
            const open = (item.open !== undefined) ? Number(item.open) : rate;
            const high = (item.high !== undefined) ? Number(item.high) : rate;
            const low = (item.low !== undefined) ? Number(item.low) : rate;
            const close = (item.close !== undefined) ? Number(item.close) : rate;

            return {
                date: item.date,
                open,
                high,
                low,
                close,
            };
        }).filter(item =>
            item.date &&
            Number.isFinite(item.open) && Number.isFinite(item.high) &&
            Number.isFinite(item.low) && Number.isFinite(item.close)
        );
    } catch (e) {
        console.error(e);
        return [];
    }
}

async function runBacktest() {
    if (!btConditions) {
        showToast('Conditions not loaded yet', 'error');
        return;
    }

    btShowError('');
    btSetRunning(true);
    const resultsCard = document.getElementById('btResultsCard');
    if (resultsCard) resultsCard.style.display = 'none';

    try {
        const types = supportedBacktestTypes(btConditions);
        const pair = document.getElementById('btPair')?.value || selectedPair;
        const days = Number(document.getElementById('btDays')?.value || 730);
        const initialCapital = Number(document.getElementById('btInitialCapital')?.value || 10000);
        const allowMultiple = !!document.getElementById('btAllowMultiple')?.checked;

        const entryType = document.getElementById('btEntryType')?.value;
        if (!types.includes(entryType)) throw new Error('Unsupported entry type: ' + entryType);

        const entryCfg = btConditions[entryType] || { parameters: {} };
        const entryParamsCfg = entryCfg.parameters || {};
        const entry = { type: entryType };
        for (const [p, pcfg] of Object.entries(entryParamsCfg)) {
            const id = `bt-entry-${p}`;
            const el = document.getElementById(id);
            if (!el) {
                entry[p] = pcfg.default ?? null;
                continue;
            }
            if (pcfg.type === 'boolean') entry[p] = !!el.checked;
            else if (pcfg.type === 'number') {
                const v = parseFloat(el.value);
                entry[p] = isNaN(v) ? (pcfg.default ?? null) : v;
            } else entry[p] = el.value || (pcfg.default ?? null);
        }

        const exitCfg = {
            max_holding_days: Number(document.getElementById('btExitMaxDays')?.value || 60),
            stop_loss_pct: Number(document.getElementById('btExitStopLossPct')?.value || 5),
            take_profit_pct: Number(document.getElementById('btExitTakeProfitPct')?.value || 10),
        };

        const useExitSignal = !!document.getElementById('btUseExitSignal')?.checked;
        if (useExitSignal) {
            const exitSignalType = document.getElementById('btExitSignalType')?.value;
            if (!types.includes(exitSignalType)) throw new Error('Unsupported exit signal type: ' + exitSignalType);
            const escfg = btConditions[exitSignalType] || { parameters: {} };
            const esp = escfg.parameters || {};
            const signal = { type: exitSignalType };
            for (const [p, pcfg] of Object.entries(esp)) {
                const id = `bt-exit-signal-${p}`;
                const el = document.getElementById(id);
                if (!el) {
                    signal[p] = pcfg.default ?? null;
                    continue;
                }
                if (pcfg.type === 'boolean') signal[p] = !!el.checked;
                else if (pcfg.type === 'number') {
                    const v = parseFloat(el.value);
                    signal[p] = isNaN(v) ? (pcfg.default ?? null) : v;
                } else signal[p] = el.value || (pcfg.default ?? null);
            }
            exitCfg.signal = signal;
        }

        const payload = {
            pair,
            days,
            entry,
            exit: exitCfg,
            initial_capital: initialCapital,
            allow_multiple_trades: allowMultiple,
        };

        const result = await fetchAPI('/api/backtest', {
            method: 'POST',
            body: JSON.stringify(payload)
        });

        if (!result || !result.success) {
            const msg = (result && (result.error || result.message)) ? (result.error || result.message) : 'Backtest failed';
            btShowError(msg);
            showToast(msg, 'error');
            return;
        }

        btResult = result;
        btSelectedTradeIndex = (Array.isArray(result.trades) && result.trades.length) ? 0 : null;

        // Preload OHLC series
        const maxDays = 3650;
        const preloadDays = Math.max(30, Math.min(Number(days) || 365, maxDays));
        btSeriesOHLC = [];
        const empty = document.getElementById('btTradeChartEmpty');
        if (empty) empty.style.display = 'block';
        btSeriesOHLC = await fetchHistoricalOHLCFor(pair, preloadDays);
        if (empty) empty.style.display = btSeriesOHLC.length ? 'none' : 'block';

        renderBacktestResults();
        setInlineBanner('btNotice', `Backtest finished for ${pair}. Review trades, drawdown, and payoff before changing the rule.`, 'success');
        showToast('Backtest complete', 'success');
    } catch (e) {
        const msg = (e && e.message) ? e.message : String(e);
        btShowError(msg);
        showToast(msg, 'error');
    } finally {
        btSetRunning(false);
    }
}

function renderBacktestResults() {
    const card = document.getElementById('btResultsCard');
    if (!card) return;
    card.style.display = (btResult && btResult.success) ? 'block' : 'none';
    if (!btResult || !btResult.success) return;

    const summary = btResult.summary || {};
    const summaryEl = document.getElementById('btSummary');
    if (summaryEl) {
        const fmt = (value, suffix = '') => {
            if (value == null || Number.isNaN(Number(value))) return '—';
            return String(value) + suffix;
        };
        const stat = (label, value) => `
            <div class="bt-stat">
                <div class="bt-stat-label">${label}</div>
                <div class="bt-stat-value">${value}</div>
            </div>
        `;
        summaryEl.innerHTML = [
            stat('Trades', fmt(summary.num_trades ?? 0)),
            stat('Win Rate', fmt(summary.win_rate_pct, '%')),
            stat('Avg Trade', fmt(summary.avg_trade_pnl_pct, '%')),
            stat('Avg Win', fmt(summary.avg_win_pnl_pct, '%')),
            stat('Avg Loss', fmt(summary.avg_loss_pnl_pct, '%')),
            stat('Profit Factor', fmt(summary.profit_factor)),
            stat('Payoff Ratio', fmt(summary.payoff_ratio)),
            stat('Total Return', fmt(summary.total_return_pct, '%')),
            stat('CAGR', fmt(summary.cagr_pct, '%')),
            stat('Final Equity', fmt(summary.final_equity)),
            stat('Max Drawdown', fmt(summary.max_drawdown_pct, '%')),
        ].join('');
    }

    const tradesEl = document.getElementById('btTrades');
    const trades = Array.isArray(btResult.trades) ? btResult.trades : [];
    if (tradesEl) {
        if (!trades.length) {
            tradesEl.innerHTML = '<div class="loading">No trades generated by this rule set</div>';
        } else {
            tradesEl.innerHTML = `
                <div style="color: #94a3b8; font-size: 13px; margin-bottom: 8px;">Tip: click a trade row to view the entry/exit chart.</div>
                <table class="bt-table">
                    <thead>
                        <tr>
                            <th>Entry Date</th>
                            <th>Entry</th>
                            <th>Exit Date</th>
                            <th>Exit</th>
                            <th>PnL %</th>
                            <th>Days</th>
                            <th>Reason</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${trades.map((t, idx) => {
                            const pnl = Number(t.pnl_pct) || 0;
                            const cls = pnl >= 0 ? 'pos' : 'neg';
                            const selected = (btSelectedTradeIndex === idx);
                            return `
                                <tr class="bt-trade-row${selected ? ' selected' : ''}" onclick="selectTrade(${idx})">
                                    <td>${t.entry_date}</td>
                                    <td>${t.entry_price}</td>
                                    <td>${t.exit_date}</td>
                                    <td>${t.exit_price}</td>
                                    <td class="bt-pnl ${cls}">${t.pnl_pct}</td>
                                    <td>${t.holding_days}</td>
                                    <td>${t.exit_reason}</td>
                                </tr>
                            `;
                        }).join('')}
                    </tbody>
                </table>
            `;
        }
    }

    renderSelectedTradeChart();
}

function selectTrade(idx) {
    btSelectedTradeIndex = idx;
    renderBacktestResults();
}

function renderSelectedTradeChart() {
    const titleEl = document.getElementById('btTradeDetailTitle');
    const headerEl = document.getElementById('btTradeDetailHeader');
    const emptyEl = document.getElementById('btTradeChartEmpty');
    const canvas = document.getElementById('btTradeChart');

    if (!titleEl || !headerEl || !canvas) return;
    const trades = (btResult && btResult.success && Array.isArray(btResult.trades)) ? btResult.trades : [];
    if (!trades.length || btSelectedTradeIndex === null || btSelectedTradeIndex === undefined) {
        headerEl.textContent = 'Select a trade above to see the chart.';
        titleEl.textContent = '';
        if (btTradeChart) {
            btTradeChart.destroy();
            btTradeChart = null;
        }
        return;
    }

    const t = trades[btSelectedTradeIndex];
    if (!t) return;

    headerEl.textContent = '';
    titleEl.textContent = `${document.getElementById('btPair')?.value || selectedPair} | ${t.entry_date} → ${t.exit_date} | PnL ${t.pnl_pct}% (${t.exit_reason})`;

    if (!Array.isArray(btSeriesOHLC) || !btSeriesOHLC.length) {
        if (emptyEl) emptyEl.style.display = 'block';
        return;
    }
    if (emptyEl) emptyEl.style.display = 'none';

    const findIndexForDate = (dateStr) => {
        if (!dateStr) return -1;
        const exact = btSeriesOHLC.findIndex(d => d && d.date === dateStr);
        if (exact !== -1) return exact;
        const fallback = btSeriesOHLC.findIndex(d => d && d.date && d.date >= dateStr);
        return fallback;
    };

    const entryIdx = findIndexForDate(t.entry_date);
    const exitIdx = findIndexForDate(t.exit_date);
    if (entryIdx < 0 || exitIdx < 0) return;

    const scope = (document.getElementById('btTradeScope')?.value || 'window');
    const pad = Number(document.getElementById('btTradeWindowDays')?.value || 30);

    // Choose which price series to display (whole history vs trade window).
    let workingSeries = btSeriesOHLC;
    if (scope !== 'full') {
        const lo = Math.min(entryIdx, exitIdx);
        const hi = Math.max(entryIdx, exitIdx);
        const p = Math.max(5, pad);
        const start = Math.max(0, lo - p);
        const end = Math.min(btSeriesOHLC.length - 1, hi + p);
        workingSeries = btSeriesOHLC.slice(start, end + 1);
    }

    // Keep entry/exit dates exactly as reported by the backtest.
    // If the trade dates fall on non-trading days (weekends/holidays), insert a synthetic bar
    // (copied from the nearest available bar) so the chart can show the exact date label.
    const hasDate = (series, dateStr) => series.some(d => d && d.date === dateStr);
    const barForDate = (dateStr) => {
        const idx = findIndexForDate(dateStr);
        if (idx < 0) return null;
        return btSeriesOHLC[idx];
    };

    const insertSyntheticIfNeeded = (series, dateStr) => {
        if (!dateStr || hasDate(series, dateStr)) return series;
        const ref = barForDate(dateStr);
        if (!ref) return series;
        const synthetic = {
            date: dateStr,
            open: Number(ref.open),
            high: Number(ref.high),
            low: Number(ref.low),
            close: Number(ref.close),
            __synthetic: true,
        };
        const next = series.concat([synthetic]);
        next.sort((a, b) => String(a.date).localeCompare(String(b.date)));
        return next;
    };

    const beforeInsertLen = workingSeries.length;
    workingSeries = insertSyntheticIfNeeded(workingSeries, t.entry_date);
    workingSeries = insertSyntheticIfNeeded(workingSeries, t.exit_date);

    if (workingSeries.length !== beforeInsertLen) {
        headerEl.textContent = 'Note: entry/exit dates include non-trading days; chart inserts synthetic bars so the labels match the trade dates.';
    } else {
        headerEl.textContent = '';
    }

    const labels = workingSeries.map(d => d.date);
    const parseNum = (v) => {
        if (v === null || v === undefined) return NaN;
        const s = String(v).replace(/,/g, '');
        const n = parseFloat(s);
        return Number.isFinite(n) ? n : NaN;
    };
    const pickClose = (d) => {
        if (!d || typeof d !== 'object') return NaN;
        if (d.close !== undefined) return parseNum(d.close);
        if (d.rate !== undefined) return parseNum(d.rate);
        if (d.open !== undefined) return parseNum(d.open);
        if (d.high !== undefined) return parseNum(d.high);
        if (d.low !== undefined) return parseNum(d.low);
        return NaN;
    };
    const closeValues = workingSeries.map(d => {
        const v = pickClose(d);
        return Number.isFinite(v) ? v : null;
    });

    const nextType = 'line';

    const entryPrice = parseNum(t.entry_price);
    const exitPrice = parseNum(t.exit_price);
    const entrySeries = new Array(labels.length).fill(null);
    const exitSeries = new Array(labels.length).fill(null);
    const entryLabelIndex = labels.indexOf(t.entry_date);
    const exitLabelIndex = labels.indexOf(t.exit_date);
    if (entryLabelIndex >= 0 && Number.isFinite(entryPrice)) entrySeries[entryLabelIndex] = entryPrice;
    if (exitLabelIndex >= 0 && Number.isFinite(exitPrice)) exitSeries[exitLabelIndex] = exitPrice;

    if (btTradeChart) {
        btTradeChart.destroy();
        btTradeChart = null;
    }

    const ctx = canvas.getContext('2d');

    // Always render a close-price line so users can see the whole series.
    const datasets = [];

    datasets.push({
        type: 'line',
        label: 'Close',
        data: closeValues,
        borderColor: '#60a5fa',
        borderWidth: 2,
        backgroundColor: 'rgba(96,165,250,0.12)',
        fill: true,
        tension: 0.2,
        pointRadius: 0,
        spanGaps: true,
    });

    datasets.push({
        type: 'line',
        label: 'Entry',
        data: entrySeries,
        borderColor: '#22c55e',
        backgroundColor: '#22c55e',
        pointRadius: 6,
        pointHoverRadius: 7,
        showLine: false,
        spanGaps: true,
    });

    datasets.push({
        type: 'line',
        label: 'Exit',
        data: exitSeries,
        borderColor: '#f97316',
        backgroundColor: '#f97316',
        pointRadius: 6,
        pointHoverRadius: 7,
        showLine: false,
        spanGaps: true,
    });

    btTradeChart = new Chart(ctx, {
        type: nextType,
        data: {
            labels,
            datasets
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            plugins: {
                legend: { display: true, labels: { color: '#cbd5e1' } },
                tooltip: { enabled: true },
            },
            scales: {
                x: { type: 'category', ticks: { color: '#94a3b8', maxTicksLimit: 12 }, grid: { color: 'rgba(148,163,184,0.15)' } },
                y: { ticks: { color: '#94a3b8' }, grid: { color: 'rgba(148,163,184,0.15)' } },
            }
        }
    });
}

async function fetchHistoricalData() {
    const chartContainer = document.getElementById('priceChart');
    const emptyState = document.getElementById('chartEmpty');

    if (chartContainer) chartContainer.style.display = 'none';
    if (emptyState) emptyState.innerHTML = '<div class="loading" style="text-align:center; padding:20px;">Loading chart data...</div>';
    if (emptyState) emptyState.style.display = 'block';

    try {
        const encodedPair = encodeURIComponent(selectedPair);
        const days = getTimeframeDays();

        if (!selectedPair || days <= 0) {
            showChartError('Invalid pair or timeframe selected');
            return;
        }

        const data = await fetchAPI(`/api/historical?pair=${encodedPair}&days=${days}`);

        if (!data) {
            showChartError('Failed to fetch historical data');
            return;
        }

        if (!Array.isArray(data)) {
            showChartError('Invalid data format received');
            return;
        }

        if (data.length === 0) {
            showChartError('No historical data available for selected timeframe');
            return;
        }

        const validData = data.filter(item =>
            item && typeof item === 'object' &&
            item.date && item.rate &&
            !isNaN(parseFloat(item.rate))
        );

        if (validData.length === 0) {
            showChartError('No valid data points in historical data');
            return;
        }

        if (chartContainer) chartContainer.style.display = 'block';
        if (emptyState) emptyState.style.display = 'none';
        updateChart(validData);
    } catch (error) {
        console.error('Historical data fetch error:', error);
        showChartError('Error loading chart data: ' + error.message);
    }
}

function showChartError(message) {
    const emptyState = document.getElementById('chartEmpty');
    const chartContainer = document.getElementById('priceChart');

    if (chartContainer) chartContainer.style.display = 'none';
    if (emptyState) {
        emptyState.innerHTML = '<div class="loading" style="color: #ef4444; text-align:center; padding:20px;">' + message + '</div>';
        emptyState.style.display = 'block';
    }

    if (chart) {
        chart.destroy();
        chart = null;
    }
}

function updateChart(data) {
    if (!data || !Array.isArray(data) || data.length === 0) {
        showChartError('No data available to display');
        return;
    }

    const validPoints = data.filter(point => {
        return point &&
               typeof point === 'object' &&
               point.date &&
               point.rate &&
               !isNaN(parseFloat(point.rate));
    });

    if (validPoints.length === 0) {
        showChartError('No valid data points to display');
        return;
    }

    const ctx = document.getElementById('priceChart').getContext('2d');
    const emptyState = document.getElementById('chartEmpty');
    if (emptyState) emptyState.style.display = 'none';

    if (chart) {
        chart.destroy();
        chart = null;
    }

    try {
        window.lastChartPoints = validPoints;
        const numericRates = validPoints.map(d => parseFloat(d.rate));
        if (typeof updatePairDetailPeriodStats === 'function') {
            updatePairDetailPeriodStats(numericRates);
        }

        const datasets = [{
            label: selectedPair + ' - ' + getTimeframeLabel(),
            data: numericRates,
            borderColor: '#3b82f6',
            backgroundColor: 'rgba(59, 130, 246, 0.1)',
            tension: 0.1,
            fill: true,
            pointRadius: 1.5
        }];

        if (typeof getArmedPriceAlertOverlayDatasets === 'function') {
            const overlays = getArmedPriceAlertOverlayDatasets(selectedPair, validPoints.length);
            overlays.forEach(ds => datasets.push(ds));
        }

        chart = new Chart(ctx, {
            type: 'line',
            data: {
                labels: validPoints.map(d => d.date),
                datasets
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                plugins: {
                    legend: { labels: { color: '#f1f5f9' } }
                },
                scales: {
                    y: {
                        ticks: { color: '#94a3b8' },
                        grid: { color: '#334155' }
                    },
                    x: {
                        ticks: { color: '#94a3b8' },
                        grid: { color: '#334155' }
                    }
                }
            }
        });
    } catch (error) {
        console.error('Chart rendering error:', error);
        showChartError('Error rendering chart: ' + error.message);
    }
}

function getTimeframeLabel() {
    if (timeframeUnit === 'weeks') {
        return timeframeValue + ' weeks';
    }
    if (timeframeUnit === 'months') {
        return timeframeValue + ' months';
    }
    return timeframeValue + ' days';
}

function initTimeframeControls() {
    const unitSelect = document.getElementById('timeframeUnit');
    const valueSelect = document.getElementById('timeframeValue');
    if (!unitSelect || !valueSelect) return;

    unitSelect.value = timeframeUnit;
    renderTimeframeOptions(timeframeUnit);
    valueSelect.value = String(timeframeValue);
}

function renderTimeframeOptions(unit) {
    const valueSelect = document.getElementById('timeframeValue');
    if (!valueSelect) return;

    let options = [];
    if (unit === 'days') {
        options = [7, 14, 30, 60, 90, 180, 365];
    } else if (unit === 'weeks') {
        options = [4, 8, 12, 24, 52];
    } else if (unit === 'months') {
        options = [1, 3, 6, 12, 24];
    }

    valueSelect.innerHTML = options
        .map(value => `<option value="${value}">${value}</option>`)
        .join('');

    if (!options.includes(timeframeValue)) {
        timeframeValue = options[0];
    }
    valueSelect.value = String(timeframeValue);
}

function changeTimeframeUnit() {
    const unitSelect = document.getElementById('timeframeUnit');
    if (!unitSelect) return;
    timeframeUnit = unitSelect.value;
    renderTimeframeOptions(timeframeUnit);
    writeDashboardState({ timeframeUnit, timeframeValue });
    updateWorkspaceSummary();
    fetchHistoricalData();
}

function changeTimeframeValue() {
    const valueSelect = document.getElementById('timeframeValue');
    if (!valueSelect) return;
    timeframeValue = Number(valueSelect.value);
    writeDashboardState({ timeframeUnit, timeframeValue });
    updateWorkspaceSummary();
    fetchHistoricalData();
}

function getTimeframeDays() {
    if (timeframeUnit === 'weeks') {
        return timeframeValue * 7;
    }
    if (timeframeUnit === 'months') {
        return timeframeValue * 30;
    }
    return timeframeValue;
}

async function fetchAlerts() {
    const alerts = await fetchAPI('/api/alerts');
    if (alerts) {
        renderAlerts(alerts);
    }
}

function formatAlertPercentChange(value) {
    const num = Number(value);
    if (!Number.isFinite(num)) {
        return '0.00%';
    }
    return `${num >= 0 ? '+' : ''}${num.toFixed(2)}%`;
}

function renderAlerts(alerts) {
    const recentAlerts = document.getElementById('recentAlerts');
    const alertHistory = document.getElementById('alertHistory');

    const content = alerts.length === 0
        ? '<div class="loading">No alerts yet</div>'
        : alerts.map(alert => `
            <div class="alert-item">
                <div class="alert-header">
                    <span class="alert-pair">${alert.pair}</span>
                    <span class="alert-change">${formatAlertPercentChange(alert.percent_change)}</span>
                </div>
                <div style="font-size: 14px; color: #cbd5e1;">
                    ${alert.old_rate} → ${alert.new_rate}
                </div>
                <div class="alert-time">${new Date(alert.timestamp).toLocaleString('en-US')}</div>
            </div>
        `).join('');

    if (recentAlerts) {
        recentAlerts.innerHTML = alerts.length === 0
            ? '<div class="loading">No recent alerts</div>'
            : alerts.slice(0, 5).map(alert => `
                <div class="alert-item">
                    <div class="alert-header">
                        <span class="alert-pair">${alert.pair}</span>
                        <span class="alert-change">${formatAlertPercentChange(alert.percent_change)}</span>
                    </div>
                    <div style="font-size: 12px; color: #94a3b8;">
                        ${new Date(alert.timestamp).toLocaleString('en-US')}
                    </div>
                </div>
            `).join('');
    }

    if (alertHistory) {
        alertHistory.innerHTML = content;
    }
}

async function loadSettings() {
    const settings = await fetchAPI('/api/settings');
    if (settings) {
        document.getElementById('trendThreshold').value = settings.trend_threshold;
        document.getElementById('detectionPeriod').value = settings.detection_period;
        document.getElementById('checkInterval').value = settings.check_interval;
        document.getElementById('alertEmail').value = settings.alert_email;
        const enableAlerts = document.getElementById('enableAlerts');
        const enableSound = document.getElementById('enableSound');
        if (enableAlerts) enableAlerts.checked = settings.enable_alerts !== false;
        if (enableSound) enableSound.checked = settings.enable_sound !== false;
        const tradeDailyRiskLimitPct = document.getElementById('tradeDailyRiskLimitPct');
        if (tradeDailyRiskLimitPct && settings.daily_risk_limit_pct !== undefined) {
            tradeDailyRiskLimitPct.value = settings.daily_risk_limit_pct;
        }
        if (typeof syncSettingsPageState === 'function') syncSettingsPageState(settings);
    }
}

async function saveSettings() {
    const settings = {
        trend_threshold: document.getElementById('trendThreshold').value,
        detection_period: document.getElementById('detectionPeriod').value,
        check_interval: document.getElementById('checkInterval').value,
        alert_email: document.getElementById('alertEmail').value,
        enable_alerts: !!document.getElementById('enableAlerts')?.checked,
        enable_sound: !!document.getElementById('enableSound')?.checked
    };

    hideInlineBanner('settingsNotice');

    const result = await fetchAPI('/api/settings', {
        method: 'POST',
        body: JSON.stringify(settings)
    });

    if (result && result.success) {
        if (typeof syncSettingsPageState === 'function') syncSettingsPageState(settings);
        setInlineBanner('settingsNotice', 'Settings saved. Monitoring will use the updated thresholds and schedule.', 'success');
        showToast('Settings saved successfully!', 'success');
    } else {
        setInlineBanner('settingsNotice', result?.error || 'Failed to save settings.', 'error');
    }
}

async function testEmail() {
    setInlineBanner('settingsNotice', 'Sending a test email...', 'info');
    const result = await fetchAPI('/api/test-email', { method: 'POST' });

    if (result) {
        if (result.success) {
            setInlineBanner('settingsNotice', result.message, 'success');
            showToast(result.message, 'success');
        } else {
            setInlineBanner('settingsNotice', result.error, 'error');
            showToast(result.error, 'error');
        }
    } else {
        setInlineBanner('settingsNotice', 'Test email failed.', 'error');
    }
}

async function loadAlertPreferences() {
    const preferences = await fetchAPI('/api/alerts/preferences');
    const conditions = await fetchAPI('/api/alerts/conditions');
    const backtestConditions = await fetchAPI('/api/backtest/conditions');
    if (preferences && conditions) {
        renderAlertPreferences(preferences, conditions);
    }
    btConditions = backtestConditions || conditions;
    if (btConditions) {
        initBacktestControls();
    }
}

function renderAlertPreferences(preferences, conditions) {
    const container = document.getElementById('alertPreferencesContainer');
    if (!container) return;

    const pairs = Object.keys(preferences).sort();
    container.innerHTML = pairs.map(pair => {
        const pref = preferences[pair];
        const alertType = pref.alert_type || 'percentage_change';

        let parametersHTML = '';
        if (conditions[alertType]) {
            const params = conditions[alertType].parameters;
            parametersHTML = Object.entries(params).map(([paramName, paramConfig]) => {
                let inputHTML = '';

                if (paramConfig.type === 'number') {
                    inputHTML = `<input type="number"
                        id="param-${pair}-${paramName}"
                        min="${paramConfig.min || 0}"
                        max="${paramConfig.max || 100}"
                        step="0.1"
                        value="${pref[paramName] !== undefined && pref[paramName] !== null ? pref[paramName] : paramConfig.default}"
                        placeholder="Default: ${paramConfig.default}">`;
                } else if (paramConfig.type === 'select') {
                    inputHTML = `<select id="param-${pair}-${paramName}" style="width: 100%; padding: 8px; background: #1e293b; border: 1px solid #334155; border-radius: 6px; color: #f1f5f9;">
                        ${paramConfig.options.map(opt => `<option value="${opt}" ${pref[paramName] === opt ? 'selected' : ''}>${opt}</option>`).join('')}
                    </select>`;
                } else if (paramConfig.type === 'boolean') {
                    inputHTML = `<label style="display: flex; align-items: center; gap: 8px; cursor: pointer;">
                        <input type="checkbox" id="param-${pair}-${paramName}" ${pref[paramName] ? 'checked' : ''} style="width: auto;">
                        <span>${paramName.replace(/_/g, ' ')}</span>
                    </label>`;
                }

                return `
                    <div class="form-group" style="margin-bottom: 12px;">
                        <label style="margin-bottom: 4px; font-size: 13px;">${paramName.replace(/_/g, ' ')} ${paramConfig.unit ? '(' + paramConfig.unit + ')' : ''}</label>
                        ${inputHTML}
                    </div>
                `;
            }).join('');
        }

        return `
            <div class="pref-item" style="border-left: 4px solid #3b82f6; padding: 16px; background: #0f172a; border-radius: 8px;">
                <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px;">
                    <div class="form-group" style="flex: 1; margin: 0;">
                        <label style="margin-bottom: 4px; font-weight: 600;">Pair</label>
                        <input type="text" value="${pair}" disabled style="background: #1e293b; font-weight: 600;">
                    </div>
                    <label style="display: flex; align-items: center; gap: 8px; cursor: pointer; margin-left: 12px;">
                        <input type="checkbox" id="enabled-${pair}" ${pref.enabled ? 'checked' : ''} style="width: auto;">
                        <span style="white-space: nowrap;">Enabled</span>
                    </label>
                </div>

                <div class="form-group">
                    <label style="margin-bottom: 4px; font-weight: 600;">Alert Type</label>
                    <select id="type-${pair}" onchange="updateAlertTypeParameters('${pair}')" style="width: 100%; padding: 12px; background: #1e293b; border: 1px solid #334155; border-radius: 6px; color: #f1f5f9;">
                        ${Object.entries(conditions).map(([typeKey, typeConfig]) =>
                            `<option value="${typeKey}" ${alertType === typeKey ? 'selected' : ''}>${typeConfig.name}</option>`
                        ).join('')}
                    </select>
                    <p style="font-size: 12px; color: #94a3b8; margin-top: 4px;">${conditions[alertType]?.description || ''}</p>
                </div>

                <div id="params-${pair}" style="margin-top: 12px; padding-top: 12px; border-top: 1px solid #334155;">
                    ${parametersHTML}
                </div>

                <button class="btn-success" style="width: 100%; margin-top: 12px; padding: 10px 16px;"
                        onclick="saveAlertPreference('${pair}')">Save Alert Configuration</button>
            </div>
        `;
    }).join('');
}

async function updateAlertTypeParameters(pair) {
    const newType = document.getElementById(`type-${pair}`).value;
    const conditions = await fetchAPI('/api/alerts/conditions');
    if (!conditions) return;
    const params = conditions[newType]?.parameters || {};

    let parametersHTML = '';
    if (params) {
        parametersHTML = Object.entries(params).map(([paramName, paramConfig]) => {
            let inputHTML = '';

            if (paramConfig.type === 'number') {
                inputHTML = `<input type="number"
                    id="param-${pair}-${paramName}"
                    min="${paramConfig.min || 0}"
                    max="${paramConfig.max || 100}"
                    step="0.1"
                    value="${paramConfig.default}"
                    placeholder="Default: ${paramConfig.default}">`;
            } else if (paramConfig.type === 'select') {
                inputHTML = `<select id="param-${pair}-${paramName}" style="width: 100%; padding: 8px; background: #1e293b; border: 1px solid #334155; border-radius: 6px; color: #f1f5f9;">
                    ${paramConfig.options.map(opt => `<option value="${opt}" ${opt === paramConfig.default ? 'selected' : ''}>${opt}</option>`).join('')}
                </select>`;
            } else if (paramConfig.type === 'boolean') {
                inputHTML = `<label style="display: flex; align-items: center; gap: 8px; cursor: pointer;">
                    <input type="checkbox" id="param-${pair}-${paramName}" ${paramConfig.default ? 'checked' : ''} style="width: auto;">
                    <span>${paramName.replace(/_/g, ' ')}</span>
                </label>`;
            }

            return `
                <div class="form-group" style="margin-bottom: 12px;">
                    <label style="margin-bottom: 4px; font-size: 13px;">${paramName.replace(/_/g, ' ')} ${paramConfig.unit ? '(' + paramConfig.unit + ')' : ''}</label>
                    ${inputHTML}
                </div>
            `;
        }).join('');
    }

    document.getElementById(`params-${pair}`).innerHTML = parametersHTML;
}

async function saveAlertPreference(pair) {
    const alertType = document.getElementById(`type-${pair}`).value;
    const enabled = document.getElementById(`enabled-${pair}`).checked;

    const data = {
        pair: pair,
        enabled: enabled,
        alert_type: alertType
    };

    const conditions = await fetchAPI('/api/alerts/conditions');
    if (!conditions) return;
    const params = conditions[alertType]?.parameters || {};

    Object.keys(params).forEach(paramName => {
        const inputElement = document.getElementById(`param-${pair}-${paramName}`);
        if (inputElement) {
            if (params[paramName].type === 'boolean') {
                data[paramName] = inputElement.checked;
            } else if (params[paramName].type === 'number') {
                const value = parseFloat(inputElement.value);
                data[paramName] = isNaN(value) ? null : value;
            } else {
                data[paramName] = inputElement.value || null;
            }
        }
    });

    const result = await fetchAPI('/api/alerts/preferences', {
        method: 'POST',
        body: JSON.stringify(data)
    });

    if (result && result.success) {
        showToast(`Alert configuration saved for ${pair}!`, 'success');
        await loadAlertPreferences();
    }
}

async function clearAlertHistory() {
    if (!confirm('Are you sure you want to clear all alert history?')) return;

    const result = await fetchAPI('/api/alerts/clear', {
        method: 'DELETE'
    });

    if (result && result.success) {
        showToast('Alert history cleared!', 'success');
        await fetchAlerts();
    }
}

async function startMonitoring() {
    const result = await fetchAPI('/api/monitoring/start', { method: 'POST' });
    if (result && result.success) {
        updateMonitoringStatus();
        showToast('Monitoring started!', 'success');
    }
}

async function stopMonitoring() {
    const result = await fetchAPI('/api/monitoring/stop', { method: 'POST' });
    if (result && result.success) {
        updateMonitoringStatus();
        showToast('Monitoring stopped', 'success');
    }
}

async function updateMonitoringStatus() {
    const status = await fetchAPI('/api/monitoring/status');

    if (status) {
        const dot = document.getElementById('statusDot');
        const text = document.getElementById('statusText');
        const startBtn = document.getElementById('startBtn');
        const stopBtn = document.getElementById('stopBtn');

        if (status.active) {
            dot.classList.add('active');
            text.textContent = 'Monitoring Active';
            startBtn.style.display = 'none';
            stopBtn.style.display = 'block';
        } else {
            dot.classList.remove('active');
            text.textContent = 'Monitoring Inactive';
            startBtn.style.display = 'block';
            stopBtn.style.display = 'none';
        }
    }
}

// Initialize on load
document.addEventListener('DOMContentLoaded', initDashboard);
