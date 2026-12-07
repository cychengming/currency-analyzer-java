(() => {
    const CONVERSATION_LIMIT = 50;
    const SVG_NS = 'http://www.w3.org/2000/svg';

    const state = {
        conversationId: null,
        conversations: [],
        abortController: null,
        sending: false,
        model: 'deepseek-flash',
        modelsLoaded: false,
        historyOpen: false,
        searchQuery: '',
        pendingHeaderDelete: false,
        confirmDeleteId: null,
        editingId: null,
        deletingIds: new Set()
    };

    const FALLBACK_MODELS = [
        { id: 'deepseek-flash', label: 'DeepSeek Flash' },
        { id: 'deepseek-pro', label: 'DeepSeek Pro' },
        { id: 'gemini', label: 'Gemini' }
    ];

    const TOOL_META = {
        get_live_rates: {
            title: 'Live Spot Rates',
            activeLabel: 'Checking live spot rates'
        },
        get_historical_series: {
            title: 'Price History',
            activeLabel: 'Loading price history'
        },
        compare_pairs: {
            title: 'Pair Comparison & Correlation',
            activeLabel: 'Comparing pairs & correlation'
        },
        analyze_pair_technicals: {
            title: 'Technical Indicators',
            activeLabel: 'Calculating technical indicators'
        },
        calculate_position_size: {
            title: 'Position Size & Risk',
            activeLabel: 'Calculating position size & risk'
        },
        list_my_alert_rules: {
            title: 'My Alert Rules',
            activeLabel: 'Loading alert rules'
        },
        get_my_alert_inbox: {
            title: 'Alert Inbox',
            activeLabel: 'Checking alert inbox'
        },
        create_alert_rule: {
            title: 'Draft Alert Rule',
            activeLabel: 'Preparing alert rule draft'
        },
        update_alert_rule_status: {
            title: 'Draft Alert Update',
            activeLabel: 'Preparing alert status update'
        },
        get_settings: {
            title: 'Risk Settings',
            activeLabel: 'Reading risk settings'
        },
        search_notes: {
            title: 'Knowledge Base Search',
            activeLabel: 'Searching knowledge notes'
        }
    };

    document.addEventListener('DOMContentLoaded', initializeAiChat);

    async function initializeAiChat() {
        const [statusResponse, authResponse] = await Promise.all([
            fetch('/api/ai/status', { credentials: 'include' }),
            fetch('/api/auth/status', { credentials: 'include' })
        ]);
        if (!statusResponse.ok) return;
        const status = await statusResponse.json();
        if (!status.enabled) return;
        if (authResponse.ok) {
            const authStatus = await authResponse.json();
            if (authStatus && authStatus.can_use_ai === false) {
                return;
            }
        }

        const openButton = document.getElementById('aiChatOpenButton');
        const panel = document.getElementById('aiChatPanel');
        const input = document.getElementById('aiChatInput');
        openButton.hidden = false;
        openButton.addEventListener('click', openChat);
        document.getElementById('aiChatCloseButton').addEventListener('click', closeChat);
        document.getElementById('aiNewConversationButton').addEventListener('click', () => startNewChat({ focusInput: true }));
        document.getElementById('aiHistoryToggleButton').addEventListener('click', toggleHistoryDrawer);
        document.getElementById('aiHistoryBackdrop').addEventListener('click', () => setHistoryOpen(false));
        document.getElementById('aiHistoryCloseButton').addEventListener('click', () => setHistoryOpen(false));
        document.getElementById('aiHistoryNewButton').addEventListener('click', () => startNewChat({ focusInput: true }));
        document.getElementById('aiHistorySearchInput').addEventListener('input', handleHistorySearch);
        document.getElementById('aiDeleteConversationButton').addEventListener('click', promptHeaderDelete);
        document.getElementById('aiDeleteCancelButton').addEventListener('click', cancelHeaderDelete);
        document.getElementById('aiDeleteConfirmButton').addEventListener('click', confirmHeaderDelete);
        document.getElementById('aiModelSelect').addEventListener('change', changeModel);
        document.getElementById('aiChatForm').addEventListener('submit', sendMessage);
        document.getElementById('aiChatStopButton').addEventListener('click', stopResponse);
        document.getElementById('aiStarterGrid').addEventListener('click', handleStarterChipClick);
        input.addEventListener('keydown', handleComposerKeydown);
        input.addEventListener('input', autoResizeComposer);
        panel.addEventListener('keydown', handlePanelKeydown);
        installPanelResize(panel);
        panel.hidden = true;

        window.openAiChatWithPrompt = async function openAiChatWithPrompt(promptText) {
            await openChat();
            if (input && typeof promptText === 'string' && promptText.trim()) {
                input.value = promptText.trim();
                autoResizeComposer();
                input.focus();
            }
        };
    }

    function installPanelResize(panel) {
        const handle = document.getElementById('aiChatResize');
        const storageKey = 'ai-chat-panel-width';
        const minimumWidth = 320;

        function maximumWidth() {
            return Math.max(minimumWidth, Math.min(window.innerWidth, 960));
        }

        function applyWidth(width) {
            const next = Math.round(Math.min(maximumWidth(), Math.max(minimumWidth, width)));
            panel.style.setProperty('--ai-chat-width', `${next}px`);
            handle.setAttribute('aria-valuemin', String(minimumWidth));
            handle.setAttribute('aria-valuemax', String(maximumWidth()));
            handle.setAttribute('aria-valuenow', String(next));
            return next;
        }

        const saved = Number(localStorage.getItem(storageKey));
        if (saved >= minimumWidth) {
            applyWidth(saved);
        }

        handle.addEventListener('pointerdown', event => {
            event.preventDefault();
            try {
                handle.setPointerCapture(event.pointerId);
            } catch {
                // Synthetic pointer events in tests have no active pointer to capture.
            }
            const move = pointerEvent => applyWidth(window.innerWidth - pointerEvent.clientX);
            const finish = pointerEvent => {
                try {
                    if (handle.hasPointerCapture(pointerEvent.pointerId)) {
                        handle.releasePointerCapture(pointerEvent.pointerId);
                    }
                } catch {
                    // The pointer was already released.
                }
                handle.removeEventListener('pointermove', move);
                handle.removeEventListener('pointerup', finish);
                handle.removeEventListener('pointercancel', finish);
                localStorage.setItem(storageKey, handle.getAttribute('aria-valuenow'));
            };
            handle.addEventListener('pointermove', move);
            handle.addEventListener('pointerup', finish);
            handle.addEventListener('pointercancel', finish);
        });

        handle.addEventListener('keydown', event => {
            const step = event.shiftKey ? 80 : 24;
            const current = Number(handle.getAttribute('aria-valuenow')) || 440;
            if (event.key === 'ArrowLeft') {
                localStorage.setItem(storageKey, String(applyWidth(current + step)));
            } else if (event.key === 'ArrowRight') {
                localStorage.setItem(storageKey, String(applyWidth(current - step)));
            } else {
                return;
            }
            event.preventDefault();
        });

        window.addEventListener('resize', () => applyWidth(Number(handle.getAttribute('aria-valuenow')) || 440));
    }

    async function openChat() {
        document.getElementById('aiChatPanel').hidden = false;
        document.getElementById('aiChatOpenButton').setAttribute('aria-expanded', 'true');
        await ensureModels();
        await loadConversations();
        document.getElementById('aiChatInput').focus();
    }

    function fillModelSelect(models) {
        const select = document.getElementById('aiModelSelect');
        if (!select) return;
        const current = select.value || state.model;
        select.replaceChildren();
        models.forEach(model => {
            const option = document.createElement('option');
            option.value = model.id;
            option.textContent = model.label;
            select.append(option);
        });
        syncModelSelect(current);
    }

    function syncModelSelect(modelId) {
        const select = document.getElementById('aiModelSelect');
        const id = modelId || 'deepseek-flash';
        if (select) {
            if (![...select.options].some(option => option.value === id)) {
                const extra = document.createElement('option');
                extra.value = id;
                extra.textContent = id;
                select.append(extra);
            }
            select.value = id;
        }
        state.model = id;
    }

    async function ensureModels() {
        if (state.modelsLoaded) {
            return;
        }
        const response = await authenticatedRequest('/api/ai/conversations/models');
        if (!response.ok) {
            fillModelSelect(FALLBACK_MODELS);
            state.modelsLoaded = true;
            return;
        }
        const models = await response.json();
        fillModelSelect(Array.isArray(models) && models.length > 0 ? models : FALLBACK_MODELS);
        state.modelsLoaded = true;
    }

    async function changeModel(event) {
        const select = event.target;
        const next = select.value;
        const previous = state.model;
        if (next === previous || state.sending) {
            return;
        }
        if (!state.conversationId) {
            state.model = next;
            return;
        }
        const response = await authenticatedRequest(
            `/api/ai/conversations/${encodeURIComponent(state.conversationId)}`,
            { method: 'PATCH', body: JSON.stringify({ model: next }) }
        );
        if (!response.ok) {
            syncModelSelect(previous);
            showError(await describeRequestFailure(response, 'Unable to change the model.'));
            return;
        }
        const updated = await response.json();
        state.model = updated.model || next;
        state.conversations = state.conversations.map(c =>
            c.id === state.conversationId ? updated : c
        );
        hideError();
    }

    function closeChat() {
        setHistoryOpen(false);
        cancelHeaderDelete();
        document.getElementById('aiChatPanel').hidden = true;
        document.getElementById('aiChatOpenButton').setAttribute('aria-expanded', 'false');
    }

    async function loadConversations() {
        const response = await authenticatedRequest(`/api/ai/conversations?limit=${CONVERSATION_LIMIT}`);
        if (!response.ok) {
            showError(await describeRequestFailure(response, 'Unable to load conversations.'));
            return;
        }
        state.conversations = await response.json();
        hideError();
        if (state.conversations.length === 0) {
            startNewChat({ focusInput: false });
            renderHistoryList();
            return;
        }
        const existing = state.conversations.find(c => c.id === state.conversationId);
        state.conversationId = existing ? existing.id : state.conversations[0].id;
        syncTopbarState();
        renderHistoryList();
        await loadMessages();
    }

    async function ensureActiveConversation() {
        if (state.conversationId) {
            return state.conversationId;
        }
        const model = document.getElementById('aiModelSelect')?.value || state.model || 'deepseek-flash';
        const response = await authenticatedRequest('/api/ai/conversations', {
            method: 'POST',
            body: JSON.stringify({ model })
        });
        if (!response.ok) {
            throw new Error(await describeRequestFailure(response, 'Unable to create a conversation.'));
        }
        const conversation = await response.json();
        state.conversationId = conversation.id;
        state.conversations = [conversation, ...state.conversations.filter(c => c.id !== conversation.id)];
        syncTopbarState();
        renderHistoryList();
        return conversation.id;
    }

    async function startNewChat({ focusInput = true, closeHistory = true } = {}) {
        if (state.sending && state.conversationId) {
            await stopResponse();
        }
        state.conversationId = null;
        state.pendingHeaderDelete = false;
        state.confirmDeleteId = null;
        state.editingId = null;
        if (closeHistory) {
            setHistoryOpen(false);
        }
        document.getElementById('aiDeleteConfirmBar').hidden = true;
        document.getElementById('aiChatMessages').replaceChildren();
        hideError();
        syncTopbarState();
        syncEmptyState();
        renderHistoryList();
        if (focusInput) {
            document.getElementById('aiChatInput').focus();
        }
    }

    async function selectConversation(conversationId) {
        if (!conversationId) return;
        if (state.sending && state.conversationId && state.conversationId !== conversationId) {
            await stopResponse();
        }
        state.conversationId = conversationId;
        state.pendingHeaderDelete = false;
        state.confirmDeleteId = null;
        state.editingId = null;
        document.getElementById('aiDeleteConfirmBar').hidden = true;
        setHistoryOpen(false);
        hideError();
        syncTopbarState();
        renderHistoryList();
        await loadMessages();
        document.getElementById('aiChatInput').focus();
    }

    async function loadMessages() {
        if (!state.conversationId) {
            document.getElementById('aiChatMessages').replaceChildren();
            syncEmptyState();
            return;
        }
        const requestedId = state.conversationId;
        const response = await authenticatedRequest(
            `/api/ai/conversations/${encodeURIComponent(requestedId)}/messages`
        );
        if (state.conversationId !== requestedId) {
            return;
        }
        if (!response.ok) {
            showError(await describeRequestFailure(response, 'Unable to load messages.'));
            return;
        }
        const messages = await response.json();
        const container = document.getElementById('aiChatMessages');
        container.replaceChildren();
        messages.forEach(message => appendMessage(
            message.role,
            message.content,
            message.reasoning,
            message.tool_calls
        ));
        syncEmptyState();
        scrollMessagesToBottom();
    }

    async function sendMessage(event) {
        event.preventDefault();
        if (state.sending) return;
        const input = document.getElementById('aiChatInput');
        const message = input.value.trim();
        if (!message) return;

        setHistoryOpen(false);
        cancelHeaderDelete();
        hideError();

        let targetConversationId;
        try {
            targetConversationId = await ensureActiveConversation();
        } catch (error) {
            showError(error.message || 'Unable to start a conversation.');
            return;
        }

        input.value = '';
        autoResizeComposer();
        document.getElementById('aiChatEmpty').hidden = true;
        const activeConv = findConversation(targetConversationId);
        if (activeConv && !activeConv.title) {
            const preview = message.replaceAll(/\s+/g, ' ').trim();
            activeConv.title = preview.length <= 60 ? preview : `${preview.slice(0, 57)}...`;
            syncTopbarState();
            renderHistoryList();
        }
        appendMessage('user', message);

        const tracker = createLiveTurnTracker(appendMessage('assistant', '', '', [], true));
        state.sending = true;
        state.abortController = new AbortController();
        updateSendingControls();

        try {
            const response = await authenticatedRequest(
                `/api/ai/conversations/${encodeURIComponent(targetConversationId)}/messages`,
                {
                    method: 'POST',
                    headers: { Accept: 'text/event-stream' },
                    body: JSON.stringify({ message }),
                    signal: state.abortController.signal
                }
            );
            if (!response.ok) {
                const error = await response.json().catch(() => ({}));
                throw new Error(error.error || `Request failed (${response.status})`);
            }
            await readEventStream(response.body, sseEvent => {
                if (state.conversationId === targetConversationId) {
                    handleSseEvent(tracker, sseEvent);
                }
            });
        } catch (error) {
            tracker.onError();
            if (error.name !== 'AbortError' && state.conversationId === targetConversationId) {
                showError(error.message || 'Unable to send message.');
            }
        } finally {
            tracker.finish();
            state.sending = false;
            state.abortController = null;
            updateSendingControls();
            if (state.conversationId === targetConversationId && !state.deletingIds.has(targetConversationId)) {
                await refreshConversationTitles();
            }
        }
    }

    function toggleHistoryDrawer() {
        setHistoryOpen(!state.historyOpen);
    }

    function setHistoryOpen(open) {
        state.historyOpen = Boolean(open);
        const drawer = document.getElementById('aiHistoryDrawer');
        const backdrop = document.getElementById('aiHistoryBackdrop');
        const trigger = document.getElementById('aiHistoryToggleButton');
        drawer.hidden = !state.historyOpen;
        backdrop.hidden = !state.historyOpen;
        trigger.setAttribute('aria-expanded', String(state.historyOpen));
        if (state.historyOpen) {
            cancelHeaderDelete();
            renderHistoryList();
            const searchInput = document.getElementById('aiHistorySearchInput');
            if (searchInput) {
                searchInput.focus();
            }
        } else {
            state.confirmDeleteId = null;
            state.editingId = null;
        }
    }

    function handleHistorySearch(event) {
        state.searchQuery = event.target.value || '';
        renderHistoryList();
    }

    function promptHeaderDelete() {
        if (!state.conversationId) return;
        setHistoryOpen(false);
        state.pendingHeaderDelete = true;
        const active = findConversation(state.conversationId);
        const title = conversationLabel(active);
        const shortTitle = title.length > 42 ? `${title.slice(0, 39)}...` : title;
        document.getElementById('aiDeleteConfirmText').textContent = `Delete "${shortTitle}"?`;
        document.getElementById('aiDeleteConfirmBar').hidden = false;
        document.getElementById('aiDeleteConfirmButton').focus();
    }

    function cancelHeaderDelete() {
        state.pendingHeaderDelete = false;
        const bar = document.getElementById('aiDeleteConfirmBar');
        if (bar) {
            bar.hidden = true;
        }
    }

    async function confirmHeaderDelete() {
        if (!state.conversationId) {
            cancelHeaderDelete();
            return;
        }
        await deleteConversation(state.conversationId, { keepHistoryOpen: false });
    }

    async function deleteConversation(conversationId, { keepHistoryOpen = false } = {}) {
        if (!conversationId || state.deletingIds.has(conversationId)) return;
        state.deletingIds.add(conversationId);
        const isActive = state.conversationId === conversationId;
        const deleteConfirmBtn = document.getElementById('aiDeleteConfirmButton');
        if (deleteConfirmBtn && isActive && state.pendingHeaderDelete) {
            deleteConfirmBtn.disabled = true;
        }

        try {
            if (isActive && state.sending) {
                state.abortController?.abort();
            }
            const response = await authenticatedRequest(
                `/api/ai/conversations/${encodeURIComponent(conversationId)}`,
                { method: 'DELETE' }
            );
            if (!response.ok && response.status !== 404) {
                showError(await describeRequestFailure(response, 'Unable to delete conversation.'));
                return;
            }
            state.conversations = state.conversations.filter(c => c.id !== conversationId);
            if (state.confirmDeleteId === conversationId) {
                state.confirmDeleteId = null;
            }
            if (state.editingId === conversationId) {
                state.editingId = null;
            }
            cancelHeaderDelete();
            if (isActive) {
                state.conversationId = null;
                document.getElementById('aiChatMessages').replaceChildren();
                syncTopbarState();
                syncEmptyState();
                if (!keepHistoryOpen) {
                    setHistoryOpen(false);
                    document.getElementById('aiChatInput').focus();
                }
            }
            renderHistoryList();
            if (typeof showToast === 'function') {
                showToast('Conversation deleted', 'success');
            }
        } catch (error) {
            showError(error.message || 'Unable to delete conversation.');
        } finally {
            state.deletingIds.delete(conversationId);
            if (deleteConfirmBtn) {
                deleteConfirmBtn.disabled = false;
            }
        }
    }

    async function renameConversation(conversationId, rawTitle) {
        const trimmed = String(rawTitle || '').replaceAll(/\s+/g, ' ').trim();
        if (!trimmed) {
            state.editingId = null;
            renderHistoryList();
            return;
        }
        const response = await authenticatedRequest(
            `/api/ai/conversations/${encodeURIComponent(conversationId)}`,
            {
                method: 'PATCH',
                body: JSON.stringify({ title: trimmed })
            }
        );
        if (!response.ok) {
            showError(await describeRequestFailure(response, 'Unable to rename conversation.'));
            return;
        }
        const updated = await response.json();
        state.conversations = state.conversations.map(c =>
            c.id === conversationId ? updated : c
        );
        state.editingId = null;
        hideError();
        syncTopbarState();
        renderHistoryList();
        if (typeof showToast === 'function') {
            showToast('Conversation renamed', 'success');
        }
    }

    function handleStarterChipClick(event) {
        const chip = event.target.closest('.ai-starter-chip');
        if (!chip || state.sending) return;
        const prompt = chip.dataset.prompt;
        if (!prompt) return;
        const input = document.getElementById('aiChatInput');
        input.value = prompt;
        autoResizeComposer();
        document.getElementById('aiChatForm').requestSubmit();
    }

    function handleComposerKeydown(event) {
        if (event.key !== 'Enter' || event.shiftKey || event.isComposing) {
            return;
        }
        event.preventDefault();
        if (!state.sending && event.target.value.trim()) {
            document.getElementById('aiChatForm').requestSubmit();
        }
    }

    function autoResizeComposer() {
        const input = document.getElementById('aiChatInput');
        if (!input) return;
        input.style.height = 'auto';
        input.style.height = `${Math.min(160, Math.max(46, input.scrollHeight))}px`;
    }

    function handlePanelKeydown(event) {
        if (event.key !== 'Escape') return;
        if (state.editingId) {
            state.editingId = null;
            renderHistoryList();
            event.stopPropagation();
            return;
        }
        if (state.confirmDeleteId) {
            state.confirmDeleteId = null;
            renderHistoryList();
            event.stopPropagation();
            return;
        }
        if (state.pendingHeaderDelete) {
            cancelHeaderDelete();
            event.stopPropagation();
            return;
        }
        if (state.historyOpen) {
            setHistoryOpen(false);
            document.getElementById('aiHistoryToggleButton').focus();
            event.stopPropagation();
        }
    }

    function findConversation(conversationId) {
        return state.conversations.find(c => c.id === conversationId) || null;
    }

    function conversationLabel(conversation) {
        if (!conversation) return 'New chat';
        const title = (conversation.title || '').trim();
        return title || 'New chat';
    }

    function syncTopbarState() {
        const active = findConversation(state.conversationId);
        const titleEl = document.getElementById('aiActiveConversationTitle');
        const deleteBtn = document.getElementById('aiDeleteConversationButton');
        const label = active ? conversationLabel(active) : 'New chat';
        titleEl.textContent = label;
        titleEl.title = label;
        deleteBtn.hidden = !state.conversationId;
        if (active && active.model) {
            syncModelSelect(active.model);
        }
    }

    function syncEmptyState() {
        const messagesEl = document.getElementById('aiChatMessages');
        const emptyEl = document.getElementById('aiChatEmpty');
        emptyEl.hidden = messagesEl.childElementCount > 0;
    }

    function renderHistoryList() {
        const listEl = document.getElementById('aiHistoryList');
        const countEl = document.getElementById('aiHistoryCount');
        if (!listEl || !countEl) return;

        const query = state.searchQuery.trim().toLowerCase();
        const filtered = query
            ? state.conversations.filter(c => conversationLabel(c).toLowerCase().includes(query))
            : state.conversations;

        const total = state.conversations.length;
        countEl.textContent = total === 1 ? '1 conversation' : `${total} conversations`;

        listEl.replaceChildren();
        if (filtered.length === 0) {
            const empty = document.createElement('div');
            empty.className = 'ai-history-empty';
            empty.textContent = query
                ? `No conversations matching "${state.searchQuery.trim()}".`
                : 'No saved conversations yet. Send a message to start one.';
            listEl.append(empty);
            return;
        }

        const groups = groupConversationsByDate(filtered);
        groups.forEach(group => {
            const label = document.createElement('div');
            label.className = 'ai-history-group-label';
            label.textContent = group.label;
            listEl.append(label);
            group.items.forEach(conversation => {
                listEl.append(buildHistoryItemElement(conversation));
            });
        });
    }

    function buildHistoryItemElement(conversation) {
        const row = document.createElement('div');
        row.className = 'ai-history-item';
        row.setAttribute('role', 'listitem');
        if (conversation.id === state.conversationId) {
            row.classList.add('is-active');
        }

        if (state.confirmDeleteId === conversation.id) {
            row.classList.add('is-confirming');
            row.append(buildRowDeleteConfirm(conversation));
            return row;
        }

        if (state.editingId === conversation.id) {
            row.append(buildRowRenameForm(conversation));
            return row;
        }

        const selectBtn = document.createElement('button');
        selectBtn.type = 'button';
        selectBtn.className = 'ai-history-select-btn';
        if (conversation.id === state.conversationId) {
            selectBtn.setAttribute('aria-current', 'true');
        }
        selectBtn.addEventListener('click', () => selectConversation(conversation.id));

        const titleSpan = document.createElement('span');
        titleSpan.className = 'ai-history-item-title';
        const title = conversationLabel(conversation);
        titleSpan.textContent = title;
        titleSpan.title = title;

        const timeSpan = document.createElement('span');
        timeSpan.className = 'ai-history-item-time';
        timeSpan.textContent = formatRelativeTime(conversation.updated_at || conversation.created_at);

        selectBtn.append(titleSpan, timeSpan);

        const actions = document.createElement('div');
        actions.className = 'ai-history-item-actions';

        const renameBtn = document.createElement('button');
        renameBtn.type = 'button';
        renameBtn.className = 'ai-history-action-btn';
        renameBtn.title = 'Rename chat';
        renameBtn.setAttribute('aria-label', `Rename ${title}`);
        renameBtn.append(createSvgIcon(['M12 20h9', 'M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z']));
        renameBtn.addEventListener('click', event => {
            event.stopPropagation();
            state.confirmDeleteId = null;
            state.editingId = conversation.id;
            renderHistoryList();
        });

        const deleteBtn = document.createElement('button');
        deleteBtn.type = 'button';
        deleteBtn.className = 'ai-history-action-btn is-danger';
        deleteBtn.title = 'Delete chat';
        deleteBtn.setAttribute('aria-label', `Delete ${title}`);
        deleteBtn.append(createSvgIcon([
            'M3 6h18',
            'M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2',
            'M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6',
            'M10 11v6',
            'M14 11v6'
        ]));
        deleteBtn.addEventListener('click', event => {
            event.stopPropagation();
            state.editingId = null;
            state.confirmDeleteId = conversation.id;
            renderHistoryList();
        });

        actions.append(renameBtn, deleteBtn);
        row.append(selectBtn, actions);
        return row;
    }

    function buildRowDeleteConfirm(conversation) {
        const wrap = document.createElement('div');
        wrap.className = 'ai-history-row-confirm';

        const text = document.createElement('span');
        text.className = 'ai-history-row-confirm-text';
        text.textContent = 'Delete this chat?';

        const buttons = document.createElement('div');
        buttons.className = 'ai-history-row-confirm-actions';

        const cancelBtn = document.createElement('button');
        cancelBtn.type = 'button';
        cancelBtn.className = 'ai-pill-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', event => {
            event.stopPropagation();
            state.confirmDeleteId = null;
            renderHistoryList();
        });

        const confirmBtn = document.createElement('button');
        confirmBtn.type = 'button';
        confirmBtn.className = 'ai-pill-btn ai-pill-btn-danger';
        confirmBtn.textContent = 'Delete';
        confirmBtn.addEventListener('click', event => {
            event.stopPropagation();
            confirmBtn.disabled = true;
            deleteConversation(conversation.id, { keepHistoryOpen: true });
        });

        buttons.append(cancelBtn, confirmBtn);
        wrap.append(text, buttons);
        return wrap;
    }

    function buildRowRenameForm(conversation) {
        const form = document.createElement('form');
        form.className = 'ai-history-rename-form';

        const input = document.createElement('input');
        input.type = 'text';
        input.className = 'ai-history-rename-input';
        input.maxLength = 120;
        input.value = conversation.title || '';
        input.placeholder = 'Conversation title...';
        input.setAttribute('aria-label', 'Conversation title');

        const saveBtn = document.createElement('button');
        saveBtn.type = 'submit';
        saveBtn.className = 'ai-pill-btn ai-pill-btn-primary';
        saveBtn.textContent = 'Save';

        const cancelBtn = document.createElement('button');
        cancelBtn.type = 'button';
        cancelBtn.className = 'ai-pill-btn';
        cancelBtn.textContent = 'Cancel';
        cancelBtn.addEventListener('click', () => {
            state.editingId = null;
            renderHistoryList();
        });

        form.addEventListener('submit', event => {
            event.preventDefault();
            renameConversation(conversation.id, input.value);
        });

        form.append(input, saveBtn, cancelBtn);
        window.requestAnimationFrame(() => {
            input.focus();
            input.select();
        });
        return form;
    }

    function createSvgIcon(paths) {
        const svg = document.createElementNS(SVG_NS, 'svg');
        svg.setAttribute('class', 'ai-icon');
        svg.setAttribute('viewBox', '0 0 24 24');
        svg.setAttribute('aria-hidden', 'true');
        paths.forEach(d => {
            const path = document.createElementNS(SVG_NS, 'path');
            path.setAttribute('d', d);
            svg.append(path);
        });
        return svg;
    }

    function groupConversationsByDate(conversations) {
        const now = new Date();
        const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
        const dayMs = 24 * 60 * 60 * 1000;
        const startOfYesterday = startOfToday - dayMs;
        const startOfWeek = startOfToday - 7 * dayMs;

        const buckets = [
            { key: 'today', label: 'Today', items: [] },
            { key: 'yesterday', label: 'Yesterday', items: [] },
            { key: 'week', label: 'Previous 7 Days', items: [] },
            { key: 'older', label: 'Older', items: [] }
        ];

        conversations.forEach(conversation => {
            const ts = Date.parse(conversation.updated_at || conversation.created_at || '');
            if (Number.isNaN(ts) || ts >= startOfToday) {
                buckets[0].items.push(conversation);
            } else if (ts >= startOfYesterday) {
                buckets[1].items.push(conversation);
            } else if (ts >= startOfWeek) {
                buckets[2].items.push(conversation);
            } else {
                buckets[3].items.push(conversation);
            }
        });

        return buckets.filter(bucket => bucket.items.length > 0);
    }

    function formatRelativeTime(isoTimestamp) {
        const ts = Date.parse(isoTimestamp || '');
        if (Number.isNaN(ts)) return '';
        const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
        if (diffSec < 60) return 'Now';
        if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m`;
        if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h`;
        if (diffSec < 604800) return `${Math.floor(diffSec / 86400)}d`;
        return new Date(ts).toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
    }

    function createLiveTurnTracker(elements) {
        const startedAt = performance.now();
        let hasAnswerStarted = false;
        let hasReasoning = false;
        let needsReasoningBreak = false;
        let userToggled = false;
        let failed = false;
        let rawAnswer = '';
        let completed = false;
        const stepElements = [];

        const summaryElement = elements.activityCard.querySelector('.ai-activity-summary');
        summaryElement.addEventListener('click', () => {
            userToggled = true;
        });

        elements.activityCard.hidden = false;
        elements.activityCard.open = false;
        elements.activityCard.dataset.state = 'working';
        elements.activityLabel.textContent = 'Analyzing request & context...';
        elements.activityLabel.classList.add('is-shimmer');
        elements.activityMeta.textContent = '0.0s';

        const timerId = window.setInterval(() => {
            const elapsedSec = ((performance.now() - startedAt) / 1000).toFixed(1);
            elements.activityMeta.textContent = `${elapsedSec}s`;
        }, 120);

        function openIfAuto() {
            if (!hasAnswerStarted && !userToggled) {
                elements.activityCard.open = true;
            }
        }

        function onReasoningDelta(delta) {
            if (!delta) return;
            elements.reasoningSection.hidden = false;
            openIfAuto();
            if (needsReasoningBreak && hasReasoning) {
                elements.thoughtBody.textContent += '\n\n';
            }
            needsReasoningBreak = false;
            hasReasoning = true;
            elements.thoughtBody.textContent += delta;
            if (!hasAnswerStarted) {
                elements.activityLabel.textContent = stepElements.length > 0
                    ? 'Analyzing tool findings...'
                    : 'Thinking...';
            }
            scrollMessagesToBottom();
        }

        function onToolStarted(payload) {
            elements.toolChain.hidden = false;
            openIfAuto();
            if (hasReasoning) {
                needsReasoningBreak = true;
            }
            const stepElement = createToolStepElement({
                step: payload.step || stepElements.length + 1,
                tool: payload.tool,
                arguments: payload.arguments,
                status: 'running',
                durationMs: null,
                summary: null
            });
            elements.toolChain.append(stepElement);
            stepElements.push(stepElement);
            if (!hasAnswerStarted) {
                elements.activityLabel.textContent = buildActiveToolLabel(payload.tool, payload.arguments);
            }
            scrollMessagesToBottom();
        }

        function onToolCompleted(payload) {
            const stepElement = findToolStepElement(stepElements, payload.step, payload.tool);
            if (stepElement) {
                updateToolStepCompletion(stepElement, payload);
            }
            maybeAppendConfirmationCard(elements.actionsContainer, payload.summary, payload.tool);
            const anyRunning = stepElements.some(el => el.dataset.status === 'running');
            if (!anyRunning && !hasAnswerStarted) {
                elements.activityLabel.textContent = 'Synthesizing results...';
            }
            scrollMessagesToBottom();
        }

        function onTextDelta(delta) {
            if (!delta) return;
            if (!hasAnswerStarted) {
                hasAnswerStarted = true;
                elements.message.classList.add('is-streaming');
                if (!userToggled) {
                    elements.activityCard.open = false;
                }
                elements.activityLabel.textContent = 'Writing response...';
            }
            rawAnswer += delta;
            renderAssistantMarkdown(elements.answerElement, rawAnswer);
            scrollMessagesToBottom();
        }

        function onCompleted() {
            completed = true;
            if (!userToggled) {
                elements.activityCard.open = false;
            }
        }

        function onError() {
            failed = true;
        }

        function finish() {
            window.clearInterval(timerId);
            elements.message.classList.remove('is-streaming');
            elements.activityLabel.classList.remove('is-shimmer');
            const elapsedMs = Math.max(0, Math.round(performance.now() - startedAt));
            if (failed) {
                elements.activityCard.dataset.state = 'error';
                elements.activityLabel.textContent = 'Assistant stopped';
                elements.activityMeta.textContent = formatDuration(elapsedMs);
                return;
            }
            if (!completed && !userToggled) {
                elements.activityCard.open = false;
            }
            elements.activityCard.dataset.state = 'done';
            if (stepElements.length === 0 && !hasReasoning) {
                elements.activityCard.hidden = true;
                return;
            }
            elements.activityLabel.textContent = buildCompletedSummaryLabel(
                stepElements.length,
                hasReasoning,
                elapsedMs
            );
            elements.activityMeta.textContent = '';
        }

        return {
            onReasoningDelta,
            onToolStarted,
            onToolCompleted,
            onTextDelta,
            onCompleted,
            onError,
            finish
        };
    }

    function handleSseEvent(tracker, sseEvent) {
        if (sseEvent.event === 'message_started') {
            const payload = JSON.parse(sseEvent.data);
            const active = findConversation(state.conversationId);
            if (active && payload.title) {
                active.title = payload.title;
                syncTopbarState();
                renderHistoryList();
            }
        } else if (sseEvent.event === 'reasoning_delta') {
            const payload = JSON.parse(sseEvent.data);
            tracker.onReasoningDelta(payload.text || '');
        } else if (sseEvent.event === 'tool_started') {
            const payload = JSON.parse(sseEvent.data);
            tracker.onToolStarted(payload);
        } else if (sseEvent.event === 'tool_completed') {
            const payload = JSON.parse(sseEvent.data);
            tracker.onToolCompleted(payload);
        } else if (sseEvent.event === 'text_delta') {
            const payload = JSON.parse(sseEvent.data);
            tracker.onTextDelta(payload.text || '');
        } else if (sseEvent.event === 'message_completed') {
            tracker.onCompleted();
        } else if (sseEvent.event === 'error') {
            const payload = JSON.parse(sseEvent.data);
            tracker.onError();
            showError(payload.message || 'The assistant could not complete the response.');
        }
    }

    function findToolStepElement(stepElements, step, tool) {
        if (step != null) {
            const byStep = stepElements.find(el => el.dataset.step === String(step));
            if (byStep) return byStep;
        }
        for (let index = stepElements.length - 1; index >= 0; index--) {
            if (stepElements[index].dataset.tool === tool && stepElements[index].dataset.status === 'running') {
                return stepElements[index];
            }
        }
        return stepElements[stepElements.length - 1] || null;
    }

    function createToolStepElement(stepData) {
        const li = document.createElement('li');
        li.className = 'ai-tool-step';
        li.dataset.step = String(stepData.step || '');
        li.dataset.tool = stepData.tool || '';
        const status = stepData.status || 'ok';
        li.dataset.status = status;

        const marker = document.createElement('span');
        marker.className = 'ai-tool-step-marker';
        marker.setAttribute('aria-hidden', 'true');
        marker.textContent = toolMarkerSymbol(status);

        const main = document.createElement('div');
        main.className = 'ai-tool-step-main';

        const row = document.createElement('div');
        row.className = 'ai-tool-step-row';

        const title = document.createElement('span');
        title.className = 'ai-tool-step-title';
        title.textContent = getToolMeta(stepData.tool).title;
        row.append(title);

        const argText = formatToolArguments(stepData.tool, stepData.arguments);
        if (argText) {
            const pill = document.createElement('span');
            pill.className = 'ai-tool-arg-pill';
            pill.textContent = argText;
            row.append(pill);
        }

        const duration = document.createElement('span');
        duration.className = 'ai-tool-duration';
        duration.textContent = status === 'running'
            ? 'Running...'
            : formatDuration(stepData.durationMs);
        row.append(duration);

        const summary = document.createElement('div');
        summary.className = 'ai-tool-step-summary';
        const summaryText = formatToolSummary(stepData.summary);
        if (summaryText) {
            summary.textContent = summaryText;
        } else {
            summary.hidden = true;
        }

        main.append(row, summary);
        li.append(marker, main);
        return li;
    }

    function updateToolStepCompletion(stepElement, payload) {
        const status = payload.status === 'error' ? 'error' : 'ok';
        stepElement.dataset.status = status;

        const marker = stepElement.querySelector('.ai-tool-step-marker');
        if (marker) {
            marker.textContent = toolMarkerSymbol(status);
        }

        const duration = stepElement.querySelector('.ai-tool-duration');
        if (duration) {
            duration.textContent = formatDuration(payload.duration_ms);
        }

        const summary = stepElement.querySelector('.ai-tool-step-summary');
        const summaryText = formatToolSummary(payload.summary);
        if (summary && summaryText) {
            summary.textContent = summaryText;
            summary.hidden = false;
        }
    }

    function toolMarkerSymbol(status) {
        if (status === 'running') return '';
        if (status === 'error') return '!';
        return '✓';
    }

    function getToolMeta(tool) {
        if (TOOL_META[tool]) {
            return TOOL_META[tool];
        }
        if (typeof tool === 'string' && tool.startsWith('mcp_') && tool.includes('__')) {
            const sep = tool.indexOf('__');
            const server = tool.slice(4, sep) || 'external';
            const remote = tool.slice(sep + 2) || 'tool';
            return {
                title: `MCP · ${server} · ${remote}`,
                activeLabel: `Querying ${formatFallbackToolName(server)} MCP`
            };
        }
        return {
            title: formatFallbackToolName(tool),
            activeLabel: 'Running assistant tool'
        };
    }

    function formatFallbackToolName(tool) {
        if (!tool || typeof tool !== 'string') return 'Assistant Tool';
        return tool
            .split('_')
            .filter(Boolean)
            .map(part => part.charAt(0).toUpperCase() + part.slice(1))
            .join(' ');
    }

    function parseJsonObject(raw) {
        if (!raw) return null;
        if (typeof raw === 'object') return raw;
        if (typeof raw !== 'string') return null;
        try {
            const parsed = JSON.parse(raw);
            return parsed && typeof parsed === 'object' ? parsed : null;
        } catch {
            return null;
        }
    }

    function formatToolArguments(tool, rawArguments) {
        const args = parseJsonObject(rawArguments);
        if (!args) return '';
        if (tool === 'compare_pairs' && args.first && args.second) {
            return args.days ? `${args.first} vs ${args.second} · ${args.days}d` : `${args.first} vs ${args.second}`;
        }
        if ((tool === 'get_historical_series' || tool === 'analyze_pair_technicals') && args.pair) {
            return args.days ? `${args.pair} · ${args.days}d` : String(args.pair);
        }
        if (tool === 'calculate_position_size') {
            return formatPositionArgs(args);
        }
        if (tool === 'search_notes' && args.query) {
            const text = String(args.query).trim();
            return text.length > 36 ? `"${text.slice(0, 33)}..."` : `"${text}"`;
        }
        if (tool === 'create_alert_rule') {
            return joinPresent([args.pair, args.condition_type, args.target_value]);
        }
        if (tool === 'update_alert_rule_status') {
            return joinPresent([args.status]);
        }
        if (tool === 'list_my_alert_rules') {
            return joinPresent([args.pair, args.status]);
        }
        if (tool === 'get_my_alert_inbox') {
            return joinPresent([
                args.pair,
                args.unread_only ? 'unread' : '',
                args.limit != null ? `limit ${args.limit}` : ''
            ]);
        }
        if (typeof tool === 'string' && tool.startsWith('mcp_')) {
            const preview = String(args.intent || args.query || args.pair || '').trim();
            if (preview) {
                return preview.length > 36 ? `${preview.slice(0, 33)}...` : preview;
            }
        }
        return args.pair ? String(args.pair) : '';
    }

    function formatPositionArgs(args) {
        const parts = [];
        if (args.pair) parts.push(String(args.pair));
        if (args.risk_pct != null) parts.push(`${args.risk_pct}% risk`);
        if (args.account_equity != null && Number.isFinite(Number(args.account_equity))) {
            parts.push(`$${Number(args.account_equity).toLocaleString('en-US')}`);
        }
        return parts.join(' · ');
    }

    function joinPresent(values) {
        return values
            .filter(value => value !== null && value !== undefined && String(value).trim() !== '')
            .map(value => String(value))
            .join(' · ');
    }

    function formatToolSummary(rawSummary) {
        const summary = parseJsonObject(rawSummary);
        if (!summary) return '';
        if (summary.status === 'error') {
            return summary.error || 'Tool returned an error';
        }
        const hints = collectSummaryHints(summary);
        return hints.slice(0, 3).join(' · ');
    }

    function collectSummaryHints(summary) {
        const hints = [];
        if (summary.pair_count != null) hints.push(`${summary.pair_count} live pairs`);
        if (summary.point_count != null) hints.push(`${summary.point_count} points`);
        if (summary.days != null && summary.point_count == null) hints.push(`${summary.days}d lookback`);
        if (summary.pearson_correlation != null && Number.isFinite(Number(summary.pearson_correlation))) {
            hints.push(`r = ${Number(summary.pearson_correlation).toFixed(2)}`);
        }
        if (summary.direction) hints.push(String(summary.direction).toUpperCase());
        if (summary.entry_source === 'live_spot') hints.push('live spot');
        if (summary.exceeds_daily_risk_limit === true) hints.push('exceeds daily limit');
        if (summary.rule_status) hints.push(`Rule ${summary.rule_status}`);
        if (summary.count != null) hints.push(`${summary.count} results`);
        if (summary.unread_count != null) hints.push(`${summary.unread_count} unread`);
        if (summary.confirmation_required === true) hints.push('Awaiting confirmation');
        if (summary.created === true) hints.push('Created');
        if (summary.updated === true) hints.push('Updated');
        if (summary.source === 'external_mcp' && summary.server) {
            hints.push(`MCP · ${summary.server}`);
            if (summary.truncated === true) hints.push('truncated');
        }
        return hints;
    }

    function buildActiveToolLabel(tool, rawArguments) {
        const base = getToolMeta(tool).activeLabel;
        const argPreview = formatToolArguments(tool, rawArguments);
        if (argPreview && argPreview.length <= 28) {
            return `${base} · ${argPreview}...`;
        }
        return `${base}...`;
    }

    function buildCompletedSummaryLabel(toolCount, hasReasoning, elapsedMs) {
        const parts = [];
        if (toolCount === 1) {
            parts.push('Used 1 tool');
        } else if (toolCount > 1) {
            parts.push(`Used ${toolCount} tools`);
        }
        if (hasReasoning) {
            parts.push(toolCount > 0 ? 'Thought' : 'Thought process');
        }
        const formattedDuration = formatDuration(elapsedMs);
        if (formattedDuration) {
            parts.push(formattedDuration);
        }
        return parts.join(' · ') || 'Completed';
    }

    function formatDuration(durationMs) {
        if (typeof durationMs !== 'number' || Number.isNaN(durationMs) || durationMs < 0) {
            return '';
        }
        if (durationMs < 1000) {
            return `${Math.round(durationMs)} ms`;
        }
        return `${(durationMs / 1000).toFixed(1)} s`;
    }

    async function stopResponse() {
        if (!state.sending || !state.conversationId) return;
        state.abortController?.abort();
        await authenticatedRequest(
            `/api/ai/conversations/${encodeURIComponent(state.conversationId)}/cancel`,
            { method: 'POST' }
        );
    }

    async function refreshConversationTitles() {
        const response = await authenticatedRequest(`/api/ai/conversations?limit=${CONVERSATION_LIMIT}`);
        if (!response.ok) return;
        const fetched = await response.json();
        state.conversations = fetched.filter(c => !state.deletingIds.has(c.id));
        syncTopbarState();
        renderHistoryList();
    }

    async function authenticatedRequest(url, options = {}) {
        const method = (options.method || 'GET').toUpperCase();
        const headers = { ...options.headers };
        if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) {
            const token = await getCsrfToken();
            if (token) headers['X-XSRF-TOKEN'] = token;
            headers['Content-Type'] = 'application/json';
        }
        return fetch(url, {
            ...options,
            method,
            headers,
            credentials: 'include'
        });
    }

    async function describeRequestFailure(response, fallback) {
        let detail = '';
        try {
            const body = await response.json();
            detail = body.error || body.message || '';
        } catch {
            // Some security and proxy responses are not JSON.
        }
        return `${detail || fallback} (HTTP ${response.status})`;
    }

    async function readEventStream(stream, onEvent) {
        if (!stream) throw new Error('The server returned an empty response stream.');
        const reader = stream.getReader();
        const decoder = new TextDecoder();
        let buffer = '';
        while (true) {
            const { value, done } = await reader.read();
            buffer += decoder.decode(value || new Uint8Array(), { stream: !done });
            buffer = buffer.replaceAll('\r\n', '\n');
            let boundary;
            while ((boundary = buffer.indexOf('\n\n')) >= 0) {
                const block = buffer.slice(0, boundary);
                buffer = buffer.slice(boundary + 2);
                dispatchEventBlock(block, onEvent);
            }
            if (done) break;
        }
        if (buffer.trim()) dispatchEventBlock(buffer, onEvent);
    }

    function dispatchEventBlock(block, onEvent) {
        let event = 'message';
        const data = [];
        block.split(/\r?\n/).forEach(line => {
            if (line.startsWith('event:')) event = line.slice(6).trim();
            if (line.startsWith('data:')) data.push(line.slice(5).trim());
        });
        if (data.length) onEvent({ event, data: data.join('\n') });
    }

    function appendMessage(role, content, reasoning, toolCalls = [], isLive = false) {
        const message = document.createElement('div');
        message.className = `ai-chat-message ai-chat-message-${role}`;
        if (role !== 'assistant') {
            message.textContent = content;
            document.getElementById('aiChatMessages').append(message);
            scrollMessagesToBottom();
            return message;
        }

        const elements = buildAssistantMessageElements(content, reasoning, toolCalls, isLive);
        elements.message = message;
        message.append(elements.activityCard, elements.answerElement, elements.actionsContainer);
        document.getElementById('aiChatMessages').append(message);
        scrollMessagesToBottom();
        return elements;
    }

    function buildAssistantMessageElements(content, reasoning, toolCalls, isLive) {
        const normalizedTools = Array.isArray(toolCalls) ? toolCalls : [];
        const hasReasoning = Boolean(reasoning && reasoning.trim());
        const hasActivity = normalizedTools.length > 0 || hasReasoning;

        const activityCard = document.createElement('details');
        activityCard.className = 'ai-activity-card';
        activityCard.hidden = !isLive && !hasActivity;
        activityCard.open = false;
        activityCard.dataset.state = isLive ? 'working' : 'done';

        const summary = document.createElement('summary');
        summary.className = 'ai-activity-summary';

        const icon = document.createElement('span');
        icon.className = 'ai-activity-icon';
        icon.setAttribute('aria-hidden', 'true');
        icon.textContent = '✦';

        const activityLabel = document.createElement('span');
        activityLabel.className = 'ai-activity-label';
        activityLabel.textContent = isLive
            ? 'Analyzing request & context...'
            : buildCompletedSummaryLabel(normalizedTools.length, hasReasoning, null);

        const activityMeta = document.createElement('span');
        activityMeta.className = 'ai-activity-meta';
        summary.append(icon, activityLabel, activityMeta);

        const activityBody = document.createElement('div');
        activityBody.className = 'ai-activity-body';

        const toolChain = document.createElement('ol');
        toolChain.className = 'ai-tool-chain';
        toolChain.hidden = normalizedTools.length === 0;
        normalizedTools.forEach((call, index) => {
            toolChain.append(createToolStepElement({
                step: index + 1,
                tool: call.tool,
                arguments: call.arguments,
                status: call.status || 'ok',
                durationMs: call.duration_ms,
                summary: call.summary
            }));
        });

        const reasoningSection = document.createElement('div');
        reasoningSection.className = 'ai-reasoning-section';
        reasoningSection.hidden = !hasReasoning;

        const reasoningHeading = document.createElement('div');
        reasoningHeading.className = 'ai-reasoning-heading';
        reasoningHeading.textContent = 'Reasoning';

        const thoughtBody = document.createElement('div');
        thoughtBody.className = 'ai-chat-thought-body';
        thoughtBody.textContent = reasoning || '';
        reasoningSection.append(reasoningHeading, thoughtBody);

        activityBody.append(toolChain, reasoningSection);
        activityCard.append(summary, activityBody);

        const answerElement = document.createElement('div');
        answerElement.className = 'ai-chat-answer';
        if (content) {
            renderAssistantMarkdown(answerElement, content);
        }

        const actionsContainer = document.createElement('div');
        actionsContainer.className = 'ai-action-confirm-list';
        actionsContainer.hidden = true;
        normalizedTools.forEach(call => {
            maybeAppendConfirmationCard(actionsContainer, call.summary, call.tool);
        });

        return {
            activityCard,
            activityLabel,
            activityMeta,
            toolChain,
            reasoningSection,
            thoughtBody,
            answerElement,
            actionsContainer
        };
    }

    function maybeAppendConfirmationCard(container, rawSummary, toolName) {
        if (!container) return;
        const summary = parseJsonObject(rawSummary);
        if (!summary || summary.confirmation_required !== true || !summary.proposal) {
            return;
        }
        const action = summary.action || toolName || '';
        if (action !== 'create_alert_rule' && action !== 'update_alert_rule_status') {
            return;
        }
        const proposal = summary.proposal;
        const storageKey = buildConfirmationStorageKey(action, proposal);
        if ([...container.children].some(child => child.dataset.confirmKey === storageKey)) {
            return;
        }

        const card = document.createElement('div');
        card.className = 'ai-action-confirm-card';
        card.dataset.confirmKey = storageKey;

        const header = document.createElement('div');
        header.className = 'ai-action-confirm-header';

        const badge = document.createElement('span');
        badge.className = 'ai-action-confirm-badge';
        badge.textContent = 'Confirmation Required';

        const heading = document.createElement('span');
        heading.className = 'ai-action-confirm-title';
        heading.textContent = action === 'create_alert_rule'
            ? 'Create Personal Alert Rule'
            : 'Update Alert Rule Status';
        header.append(badge, heading);

        const details = document.createElement('dl');
        details.className = 'ai-action-confirm-details';
        buildProposalRows(action, proposal).forEach(({ label, value }) => {
            const dt = document.createElement('dt');
            dt.textContent = label;
            const dd = document.createElement('dd');
            dd.textContent = value;
            details.append(dt, dd);
        });

        const errorLine = document.createElement('div');
        errorLine.className = 'ai-action-confirm-error';
        errorLine.hidden = true;

        const footer = document.createElement('div');
        footer.className = 'ai-action-confirm-footer';

        const remembered = readConfirmationState(storageKey);
        if (remembered) {
            applyConfirmationOutcome(card, footer, remembered);
        } else {
            const confirmBtn = document.createElement('button');
            confirmBtn.type = 'button';
            confirmBtn.className = 'ai-pill-btn ai-pill-btn-primary';
            confirmBtn.textContent = action === 'create_alert_rule'
                ? 'Confirm & Create'
                : 'Confirm Update';

            const dismissBtn = document.createElement('button');
            dismissBtn.type = 'button';
            dismissBtn.className = 'ai-pill-btn';
            dismissBtn.textContent = 'Dismiss';

            confirmBtn.addEventListener('click', async () => {
                confirmBtn.disabled = true;
                dismissBtn.disabled = true;
                confirmBtn.textContent = 'Saving...';
                errorLine.hidden = true;
                try {
                    const response = await executeConfirmedAlertAction(action, proposal);
                    if (!response.ok) {
                        const message = await describeRequestFailure(response, 'Unable to save alert rule change.');
                        errorLine.textContent = message;
                        errorLine.hidden = false;
                        confirmBtn.disabled = false;
                        dismissBtn.disabled = false;
                        confirmBtn.textContent = action === 'create_alert_rule'
                            ? 'Confirm & Create'
                            : 'Confirm Update';
                        return;
                    }
                    const outcome = action === 'create_alert_rule' ? 'created' : 'updated';
                    writeConfirmationState(storageKey, outcome);
                    applyConfirmationOutcome(card, footer, outcome);
                    if (typeof showToast === 'function') {
                        showToast(
                            outcome === 'created' ? 'Alert rule created' : 'Alert rule updated',
                            'success'
                        );
                    }
                    if (typeof refreshAlertsV2 === 'function') {
                        refreshAlertsV2();
                    }
                } catch (error) {
                    errorLine.textContent = error.message || 'Unable to save alert rule change.';
                    errorLine.hidden = false;
                    confirmBtn.disabled = false;
                    dismissBtn.disabled = false;
                    confirmBtn.textContent = action === 'create_alert_rule'
                        ? 'Confirm & Create'
                        : 'Confirm Update';
                }
            });

            dismissBtn.addEventListener('click', () => {
                writeConfirmationState(storageKey, 'dismissed');
                applyConfirmationOutcome(card, footer, 'dismissed');
            });

            footer.append(confirmBtn, dismissBtn);
        }

        card.append(header, details, errorLine, footer);
        container.append(card);
        container.hidden = false;
    }

    async function executeConfirmedAlertAction(action, proposal) {
        if (action === 'create_alert_rule') {
            const payload = {
                pair: proposal.pair,
                nickname: proposal.nickname,
                condition_type: proposal.condition_type,
                target_value: proposal.target_value,
                window_days: proposal.window_days,
                ma_short_period: proposal.ma_short_period,
                ma_long_period: proposal.ma_long_period,
                signal_type: proposal.signal_type,
                frequency: proposal.frequency,
                cooldown_seconds: proposal.cooldown_seconds,
                notify_email: proposal.notify_email
            };
            return authenticatedRequest('/api/alert-rules', {
                method: 'POST',
                body: JSON.stringify(payload)
            });
        }
        return authenticatedRequest(`/api/alert-rules/${encodeURIComponent(proposal.rule_id)}`, {
            method: 'PUT',
            body: JSON.stringify({ status: proposal.target_status })
        });
    }

    function buildProposalRows(action, proposal) {
        const rows = [];
        if (proposal.pair) rows.push({ label: 'Pair', value: String(proposal.pair) });
        if (proposal.nickname) rows.push({ label: 'Label', value: String(proposal.nickname) });
        if (action === 'create_alert_rule') {
            rows.push({ label: 'Condition', value: formatAlertCondition(proposal) });
            if (proposal.current_rate != null && Number.isFinite(Number(proposal.current_rate))) {
                rows.push({
                    label: 'Current Spot',
                    value: Number(proposal.current_rate).toLocaleString('en-US', { maximumFractionDigits: 6 })
                });
            }
            if (proposal.frequency) rows.push({ label: 'Frequency', value: String(proposal.frequency) });
            rows.push({ label: 'Email Alert', value: proposal.notify_email === false ? 'Off' : 'On' });
        } else {
            if (proposal.condition_type) {
                rows.push({ label: 'Condition', value: formatAlertCondition(proposal) });
            }
            rows.push({
                label: 'Status Change',
                value: `${proposal.current_status || 'CURRENT'} -> ${proposal.target_status || ''}`
            });
        }
        return rows;
    }

    function formatAlertCondition(proposal) {
        const type = String(proposal.condition_type || '');
        const target = proposal.target_value;
        if (type === 'cross_above') return `Cross Above ${target}`;
        if (type === 'cross_below') return `Cross Below ${target}`;
        if (type === 'pct_move') {
            const days = proposal.window_days ? ` (${proposal.window_days}d)` : '';
            return `±${target}% Move${days}`;
        }
        if (type === 'ma_crossover') {
            const shortMa = proposal.ma_short_period || 20;
            const longMa = proposal.ma_long_period || 50;
            const signal = proposal.signal_type || 'both';
            return `MA ${shortMa}/${longMa} Crossover (${signal})`;
        }
        return type || 'Alert condition';
    }

    function applyConfirmationOutcome(card, footer, outcome) {
        card.dataset.outcome = outcome;
        footer.replaceChildren();
        const status = document.createElement('span');
        status.className = `ai-action-confirm-status is-${outcome}`;
        if (outcome === 'created') {
            status.textContent = '✓ Alert rule created';
        } else if (outcome === 'updated') {
            status.textContent = '✓ Alert rule updated';
        } else {
            status.textContent = 'Dismissed — no changes saved';
        }
        footer.append(status);
    }

    function buildConfirmationStorageKey(action, proposal) {
        return `ai-confirm:${state.conversationId || 'live'}:${action}:${JSON.stringify(proposal)}`;
    }

    function readConfirmationState(key) {
        try {
            return sessionStorage.getItem(key);
        } catch {
            return null;
        }
    }

    function writeConfirmationState(key, value) {
        try {
            sessionStorage.setItem(key, value);
        } catch {
            // Ignore storage quota or private-mode restrictions.
        }
    }

    function renderAssistantMarkdown(container, markdownText) {
        container.replaceChildren();
        if (!markdownText) return;
        const lines = String(markdownText).replaceAll('\r\n', '\n').split('\n');
        const parser = {
            container,
            listElement: null,
            listTag: '',
            codeLines: null
        };
        for (const line of lines) {
            processMarkdownLine(parser, line);
        }
        if (parser.codeLines) {
            appendCodeBlock(container, parser.codeLines);
        }
    }

    function processMarkdownLine(parser, line) {
        if (line.trimStart().startsWith('```')) {
            closeOpenList(parser);
            if (parser.codeLines) {
                appendCodeBlock(parser.container, parser.codeLines);
                parser.codeLines = null;
            } else {
                parser.codeLines = [];
            }
            return;
        }
        if (parser.codeLines) {
            parser.codeLines.push(line);
            return;
        }
        const trimmed = line.trim();
        if (!trimmed) {
            closeOpenList(parser);
            return;
        }
        if (appendHeadingOrRule(parser, trimmed)) {
            return;
        }
        if (appendListLine(parser, trimmed)) {
            return;
        }
        closeOpenList(parser);
        const paragraph = document.createElement('p');
        appendInlineFormatted(paragraph, line);
        parser.container.append(paragraph);
    }

    function appendHeadingOrRule(parser, trimmed) {
        if (trimmed === '---' || trimmed === '***') {
            closeOpenList(parser);
            parser.container.append(document.createElement('hr'));
            return true;
        }
        const headingLevel = countHeadingHashes(trimmed);
        if (headingLevel === 0) return false;
        closeOpenList(parser);
        const heading = document.createElement(headingLevel <= 2 ? 'h3' : 'h4');
        appendInlineFormatted(heading, trimmed.slice(headingLevel + 1));
        parser.container.append(heading);
        return true;
    }

    function countHeadingHashes(trimmed) {
        if (trimmed.startsWith('### ') || trimmed.startsWith('#### ')) {
            return trimmed.startsWith('#### ') ? 4 : 3;
        }
        if (trimmed.startsWith('## ')) return 2;
        if (trimmed.startsWith('# ')) return 1;
        return 0;
    }

    function appendListLine(parser, trimmed) {
        const isBullet = trimmed.startsWith('- ') || trimmed.startsWith('* ');
        const orderedText = parseOrderedListItem(trimmed);
        if (!isBullet && orderedText === null) return false;

        const targetTag = isBullet ? 'ul' : 'ol';
        if (!parser.listElement || parser.listTag !== targetTag) {
            parser.listElement = document.createElement(targetTag);
            parser.listTag = targetTag;
            parser.container.append(parser.listElement);
        }
        const item = document.createElement('li');
        appendInlineFormatted(item, isBullet ? trimmed.slice(2) : orderedText);
        parser.listElement.append(item);
        return true;
    }

    function parseOrderedListItem(trimmed) {
        let index = 0;
        while (index < trimmed.length && index < 4 && trimmed[index] >= '0' && trimmed[index] <= '9') {
            index++;
        }
        if (index > 0 && trimmed.slice(index, index + 2) === '. ') {
            return trimmed.slice(index + 2);
        }
        return null;
    }

    function closeOpenList(parser) {
        parser.listElement = null;
        parser.listTag = '';
    }

    function appendCodeBlock(container, codeLines) {
        const pre = document.createElement('pre');
        const code = document.createElement('code');
        code.textContent = codeLines.join('\n');
        pre.append(code);
        container.append(pre);
    }

    function appendInlineFormatted(parent, text) {
        let cursor = 0;
        while (cursor < text.length) {
            const boldPos = text.indexOf('**', cursor);
            const codePos = text.indexOf('`', cursor);
            const nextToken = pickNextInlineToken(boldPos, codePos);
            if (!nextToken) {
                parent.append(document.createTextNode(text.slice(cursor)));
                break;
            }
            if (nextToken.pos > cursor) {
                parent.append(document.createTextNode(text.slice(cursor, nextToken.pos)));
            }
            const endPos = text.indexOf(nextToken.delimiter, nextToken.pos + nextToken.delimiter.length);
            if (endPos < 0) {
                parent.append(document.createTextNode(text.slice(nextToken.pos)));
                break;
            }
            const node = document.createElement(nextToken.tag);
            node.textContent = text.slice(nextToken.pos + nextToken.delimiter.length, endPos);
            parent.append(node);
            cursor = endPos + nextToken.delimiter.length;
        }
    }

    function pickNextInlineToken(boldPos, codePos) {
        const hasBold = boldPos >= 0;
        const hasCode = codePos >= 0;
        if (!hasBold && !hasCode) return null;
        if (hasCode && (!hasBold || codePos < boldPos)) {
            return { pos: codePos, delimiter: '`', tag: 'code' };
        }
        return { pos: boldPos, delimiter: '**', tag: 'strong' };
    }

    function scrollMessagesToBottom() {
        const messages = document.getElementById('aiChatMessages');
        messages.scrollTop = messages.scrollHeight;
    }

    function showError(message) {
        const error = document.getElementById('aiChatError');
        error.textContent = message;
        error.hidden = false;
    }

    function hideError() {
        const error = document.getElementById('aiChatError');
        error.textContent = '';
        error.hidden = true;
    }

    function updateSendingControls() {
        const sendBtn = document.getElementById('aiChatSendButton');
        sendBtn.disabled = state.sending;
        sendBtn.hidden = state.sending;
        document.getElementById('aiChatStopButton').hidden = !state.sending;
        document.getElementById('aiChatInput').disabled = state.sending;
        document.getElementById('aiModelSelect').disabled = state.sending;
        document.getElementById('aiNewConversationButton').disabled = state.sending;
    }
})();
