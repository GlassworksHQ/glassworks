/* global cloneInto */
// One native More Info visit. HA's own controls own all commands, picker callbacks and navigation.
// Only the extension's top-document port asks for this. Nothing in the URL can ask for a child.
function continueMoreInfo(request) {
  "use strict";
  const { origin, userId, entityId, parents, kind } = request;
  const valid = id => typeof id === "string" && /^[a-z0-9_]+\.[a-z0-9_]+$/.test(id);
  const domain = valid(entityId) && entityId.split(".")[0];
  let fields = request.scriptFields;
  delete request.scriptFields;
  if (fields !== undefined && (kind != null || domain !== "script")) return;
  const edit = (kind === "edit_colors" && domain === "light") ||
    (kind === "edit_positions" && (domain === "cover" || domain === "valve")) ||
    (kind === "edit_presets" && domain === "timer");
  const allowed = edit || (kind === "browse_media" && domain === "media_player") ||
    (kind === "siren_controls" && domain === "siren") || (kind === "segment_mapping" && domain === "vacuum");
  if (window !== window.top || location.origin !== origin || !userId || !domain ||
      !Array.isArray(parents) || (kind != null && !allowed)) return;

  const path = location.pathname;
  const deadline = performance.now() + 30000;
  let timer;
  let restored = false;
  let mapping = false;
  const interrupts = ["pagehide", "popstate", "pointerdown", "keydown"];
  if (fields !== undefined) interrupts.push("input");
  function stop() {
    fields = undefined;
    clearTimeout(timer);
    for (const name of interrupts) window.removeEventListener(name, stop, true);
  }

  // Lit imports the control, then the child view, then the mapping button after a registry read.
  // Retry only while this document still owns the original request.
  function check() {
    try {
      const expired = performance.now() >= deadline;
      if (location.pathname === path && !step(expired) && !expired) {
        timer = setTimeout(check, 100);
        return;
      }
    } catch { /* Another frontend build: leave the ordinary dialog available. */ }
    stop();
  }

  function step(expired) {
    // HA temporarily strips the deep link on startup. A different entity supersedes this request.
    const current = new URLSearchParams(location.search).get("more-info-entity-id");
    if (current !== null && current !== entityId) return true;
    const root = document.querySelector("home-assistant");
    const hass = root?.wrappedJSObject?.hass;
    if (!hass?.user) return false;
    if (hass.user.id !== userId) return true;
    const el = root.shadowRoot?.querySelector("ha-more-info-dialog");
    const dialog = el?.wrappedJSObject;
    if (!dialog || !dialog._open) return false;
    if (dialog._entityId !== entityId || !hass.states?.[entityId]) return true;
    if (!restored) {
      restored = true;
      if (parents.length && dialog._parentEntityIds?.length === 0) {
        const visible = parents.filter(id => valid(id) && hass.states[id]);
        if (visible.length) dialog._parentEntityIds = cloneInto(visible, window);
      }
    }
    if ((!kind && fields === undefined) || dialog._currView !== "info") return true;
    if ((edit || kind === "segment_mapping") && !hass.user.is_admin) return true;
    if (mapping ? dialog._childView?.viewTag !== "ha-more-info-view-vacuum-clean-areas" : dialog._childView) return true;
    if (expired) return fallback(dialog);
    if (mapping) return openMapping(el, dialog);
    const info = el.shadowRoot?.querySelector("ha-more-info-info");
    if (edit) {
      // HA renders this action only for an administrator with a supported registry entry.
      if (dialog._infoEditMode !== false || typeof dialog._handleToggleInfoEditModeEvent !== "function") return true;
      if (dialog._entry === null) return true;
      if (info?.wrappedJSObject?.entityId !== entityId || dialog._entry?.entity_id !== entityId ||
          !el.shadowRoot.querySelector('ha-dropdown-item[value="toggle_edit"]')) return false;
      // Favorites send an explicit true. The menu's deferred toggle could turn editing back off.
      info.dispatchEvent(new CustomEvent("toggle-edit-mode", { bubbles: true, composed: true, detail: true }));
      return true;
    }
    const content = info?.shadowRoot?.querySelector("more-info-content");
    const control = content?.shadowRoot?.querySelector("more-info-" + domain);
    const action = control?.wrappedJSObject;
    if (!action?.stateObj || !control.shadowRoot) return false;
    if (action.stateObj.entity_id !== entityId) return true;
    if (fields !== undefined) return seedScriptForm(info, action, fields);
    if (kind === "browse_media") {
      if (!control.shadowRoot.querySelector("#media-control-row-button-browse_media")) return false;
      action._showBrowseMedia?.();
    } else if (kind === "siren_controls") {
      if (!control.shadowRoot.querySelector("ha-button")) return false;
      action._showAdvancedControlsDialog?.();
    } else {
      if (!control.shadowRoot.querySelector(".clean-areas-button:enabled")) return false;
      if (typeof action._handleCleanAreas !== "function") return fallback(dialog);
      action._handleCleanAreas();
      mapping = true;
      return false;
    }
    return true;
  }

  // Configure previously opened Settings, where an admin can still choose Segment mapping.
  function fallback(dialog) {
    if (kind === "segment_mapping" && typeof dialog._goToSettings === "function") {
      if (mapping) dialog._goBack();
      dialog._goToSettings();
    }
    return true;
  }

  function openMapping(el, dialog) {
    // Only HA's own admin-only Configure button or gear can open the editor.
    const areas = el.shadowRoot.querySelector("ha-more-info-view-vacuum-clean-areas");
    const gear = el.shadowRoot.querySelector("ha-more-info-view-vacuum-clean-areas-header-action");
    if (areas?.wrappedJSObject?.params?.entityId !== entityId) return false;
    if (areas.shadowRoot?.querySelector(".empty-content ha-button")) {
      if (typeof areas.wrappedJSObject._openSegmentMapping !== "function") return fallback(dialog);
      areas.wrappedJSObject._openSegmentMapping();
    } else if (gear?.wrappedJSObject?.params?.entityId === entityId && gear.shadowRoot?.querySelector("ha-icon-button")) {
      if (typeof gear.wrappedJSObject._handleClick !== "function") return fallback(dialog);
      gear.wrappedJSObject._handleClick();
    } else return false;
    return true;
  }

  // more-info-script resolves a renamed script through its registry entry. Wait for the same answer.
  function seedScriptForm(info, action, json) {
    // January consumes services through context. step already checked the page's user.
    if (action.hass && action.hass.user?.id !== userId) return true;
    if (action.entry === undefined) return false;
    if (action.entry && action.entry.entity_id !== entityId) return true;
    if (info.wrappedJSObject.data != null || action.data != null) return true;
    const name = action.entry?.unique_id || entityId.split(".")[1];
    const live = (action._services ?? action.hass?.services)?.script?.[name]?.fields;
    if (!live || action._scriptData?.action !== "script." + name) return false;
    if (typeof json !== "string" || json.length > 16384 || new TextEncoder().encode(json).length > 16384) return true;
    const supplied = JSON.parse(json);
    const validKey = key => key.isWellFormed() && !["__proto__", "constructor", "prototype"].includes(key);
    let count = 0;
    function validValue(value, depth) {
      if (++count > 512 || depth > 8) return false;
      if (typeof value === "string") return value.isWellFormed();
      if (value === null || typeof value !== "object") return typeof value !== "number" || Number.isFinite(value);
      return Object.keys(value).every(key => validKey(key) && validValue(value[key], depth + 1));
    }
    if (!supplied || typeof supplied !== "object" || Array.isArray(supplied) ||
        Object.keys(supplied).length > 64 || !validValue(supplied, 0)) return true;
    const data = Object.create(null);
    for (const [key, value] of Object.entries(supplied)) {
      if (Object.prototype.hasOwnProperty.call(live, key)) data[key] = value;
    }
    // Even an empty data object tells ha-service-control to skip field defaults. With no live
    // field left there's nothing to fill in: leave the draft and its defaults alone.
    if (!Object.keys(data).length) return true;
    // The first render can populate defaults before delivery. more-info-script prefers that
    // draft to its data property. With initial data HA adds only missing required booleans.
    if (action._scriptData.data != null) {
      if (typeof action._scriptDataChanged !== "function") return true;
      for (const [key, field] of Object.entries(live)) {
        if (!(key in data) && field.required && field.default === undefined && field.selector && "boolean" in field.selector) {
          if (!validKey(key)) return true;
          data[key] = false;
        }
      }
      action._scriptDataChanged(cloneInto({ detail: { value: { data } } }, window));
    }
    info.wrappedJSObject.data = cloneInto(data, window);
    return true;
  }

  for (const name of interrupts) window.addEventListener(name, stop, true);
  check();
  return stop;
}
